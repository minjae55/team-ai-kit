package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kit.core.AlertWatch;
import kit.core.KitEnv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 화면 대화: 메시지 하나마다 Claude Code를 사람 없이(-p) 실행하고, 진행 과정과 답을 화면이 받아 가게 쌓아 둔다.
 * 같은 대화의 다음 메시지는 세션을 이어서(--resume) 보낸다.
 * 화면에서는 중간에 권한을 물을 수 없으므로, 보내기 전에 고른 권한 단계만 허용하고 나머지는 막는다(dontAsk).
 */
public final class ChatRunner {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Chat> CHATS = new ConcurrentHashMap<String, Chat>();

    /** 테스트용: claude 대신 실행할 파일 */
    static String claudeOverride;

    public static void useClaudeForTest(String exe) {
        claudeOverride = exe;
    }

    /** 테스트용: codex·gemini 대신 실행할 파일 */
    static final Map<String, String> EXE_OVERRIDE = new ConcurrentHashMap<String, String>();

    /** 모델 이름은 claude.cmd가 cmd.exe를 거치므로 명령으로 해석될 문자를 막는다. 비우면 도구의 기본 모델 */
    static String checkModel(String model) {
        String m = model == null ? "" : model.trim();
        if (m.length() > 80) {
            throw new IllegalArgumentException("모델은(는) 80자까지예요");
        }
        if (!m.matches("[A-Za-z0-9._:\\[\\]-]*") || m.startsWith("-")) {
            throw new IllegalArgumentException("모델 이름에는 영문·숫자·. _ : - [ ] 만 쓸 수 있어요");
        }
        return m;
    }

    public static final class Chat {
        final List<Map<String, Object>> events = new ArrayList<Map<String, Object>>();
        volatile boolean done;
        volatile String sessionId;
        volatile Process process;
        volatile boolean stopped;   // 사람이 멈췄으면 "답을 받지 못했어요"를 덧붙이지 않는다
    }

    private final KitEnv env;

    public ChatRunner(KitEnv env) {
        this.env = env;
    }

    /** 권한 단계별 허용 도구. 비밀값 읽기·푸시·삭제는 어느 단계에서도 막는다 */
    String[] tools(String mode) {
        return tools(mode, null);
    }

    /** extra: 사람이 화면에서 "이 명령 허용"을 누른 규칙(세션마다). 막는 목록이 우선이라 비밀값·푸시·삭제는 그래도 막힌다 */
    String[] tools(String mode, List<String> extra) {
        String skills = env.home().resolve(".claude").resolve("skills").toString();
        List<String> allowed = new ArrayList<String>(Arrays.asList(
                "Read", "Grep", "Glob", "Skill", "TodoWrite",
                "Bash(bash " + skills + "/*)", "Bash(python3 " + skills + "/*)",
                "Bash(git log *)", "Bash(git show *)", "Bash(git diff *)", "Bash(git status*)", "Bash(ls *)", "Bash(date *)",
                "Bash(head *)", "Bash(tail *)", "Bash(wc *)"));
        // 키트 안내(kit-assistant)가 부르는 읽기 전용 kit 명령. AI가 쓰는 경로 표기가 여러 가지라 모두 연다
        String kitAbs = env.home().resolve(".kit").resolve("bin").resolve("kit").toString().replace('\\', '/');
        for (String kit : Arrays.asList("kit", "kit.cmd", "~/.kit/bin/kit", "~/.kit/bin/kit.cmd", kitAbs, kitAbs + ".cmd")) {
            for (String sub : Arrays.asList("notices", "status", "conflicts", "archive list")) {
                allowed.add("Bash(" + kit + " " + sub + "*)");
            }
        }
        if ("edit".equals(mode) || "test".equals(mode)) {
            allowed.addAll(Arrays.asList("Edit", "Write", "NotebookEdit", "Bash(mkdir *)"));
        }
        if ("test".equals(mode)) {
            allowed.addAll(Arrays.asList("Bash(./gradlew *)", "Bash(sh gradlew *)", "Bash(gradle *)", "Bash(mvn *)",
                    "Bash(./mvnw *)", "Bash(npm test*)", "Bash(npm run *)", "Bash(pnpm test*)", "Bash(yarn test*)"));
        }
        if (extra != null) {
            for (String r : extra) {
                if (r != null && isAllowRule(r)) {
                    allowed.add(r);
                }
            }
        }
        String denied = String.join(",",
                "Read(**/.env*)", "Read(**/*.cnf)", "Read(**/application-local*)", "Read(**/*secret*)", "Read(**/*.pem)",
                "Read(**/compose.override*)", "Bash(git push*)", "Bash(git reset --hard*)", "Bash(rm *)", "Bash(sudo *)",
                "Bash(curl *)", "Bash(wget *)", "WebFetch", "WebSearch");
        return new String[]{String.join(",", allowed), denied};
    }

    /** 메시지를 보낸다. 돌려준 id로 진행 과정을 받아 간다 */
    public String send(String dir, String message, String sessionId, String mode) throws IOException {
        return send(dir, message, sessionId, mode, null);
    }

    public String send(String dir, String message, String sessionId, String mode, List<String> extraAllow) throws IOException {
        return send(dir, message, sessionId, mode, extraAllow, null);
    }

    public String send(String dir, String message, String sessionId, String mode, List<String> extraAllow, String model) throws IOException {
        model = checkModel(model);
        if (message == null || message.trim().isEmpty()) {
            throw new IllegalArgumentException("메시지가 비어 있어요");
        }
        if (message.length() > 8000) {
            throw new IllegalArgumentException("메시지가 너무 길어요 (8000자까지)");
        }
        Path project = Paths.get(dir == null ? "" : dir.trim()).toAbsolutePath().normalize();
        if (!Files.isDirectory(project)) {
            throw new IllegalArgumentException("프로젝트 폴더가 없어요: " + project);
        }
        String m = mode == null ? "read" : mode;
        if (!m.matches("read|edit|test")) {
            throw new IllegalArgumentException("권한 단계는 read, edit, test 중 하나예요");
        }
        String path = AlertWatch.withToolPaths(System.getenv("PATH"), env.home());
        String exe = claudeOverride != null ? claudeOverride : AlertWatch.resolveExecutable("claude", path);
        String[] t = tools(m, extraAllow);
        // 메시지는 인자가 아니라 표준 입력으로 넘긴다: Windows의 claude.cmd는 cmd.exe를 거쳐
        // 여러 줄 인자가 첫 줄에서 잘리고, & 같은 문자가 명령으로 해석될 수 있다
        List<String> cmd = new ArrayList<String>(Arrays.asList(exe, "-p",
                "--output-format", "stream-json", "--verbose", "--max-turns", "40",
                "--permission-mode", "dontAsk", "--allowedTools", t[0], "--disallowedTools", t[1]));
        if (sessionId != null && sessionId.matches("[0-9a-fA-F-]{8,64}")) {
            cmd.add("--resume");
            cmd.add(sessionId);
        }
        if (model != null && !model.isEmpty()) {
            cmd.add("--model");
            cmd.add(model);
        }
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(project.toFile()).redirectErrorStream(true);
        pb.environment().putAll(AlertWatch.projectEnv(project));   // 팀 스킬 DB·지표 스크립트 접속 설정
        pb.environment().put("PATH", path);
        Chat chat = new Chat();
        chat.sessionId = sessionId;
        String id = newId();
        CHATS.put(id, chat);
        add(chat, event("start", "권한: " + label(m) + " · " + project.getFileName()));
        try {
            chat.process = pb.start();
        } catch (IOException e) {
            add(chat, event("error", "Claude Code를 실행하지 못했어요 (" + e.getMessage() + "). Claude Code가 설치돼 있는지 확인하세요"));
            chat.done = true;
            return id;
        }
        try (java.io.OutputStream in = chat.process.getOutputStream()) {
            in.write(message.trim().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            add(chat, event("error", "메시지를 Claude Code에 넘기지 못했어요 (" + e.getMessage() + ")"));
        }
        Thread reader = new Thread(() -> read(chat), "kit-chat-" + id);
        reader.setDaemon(true);
        reader.start();
        return id;
    }

    /** 고른 AI 도구로 보낸다. claude는 send, codex·gemini는 각 CLI의 JSON 출력을 같은 로그 형식으로 바꿔 쌓는다 */
    public String sendWith(String tool, String dir, String message, String sessionId, String mode) throws IOException {
        return sendWith(tool, dir, message, sessionId, mode, null);
    }

    /** extraAllow는 Claude에만 쓴다 (Codex·Gemini는 명령 단위 허용 목록이 없다) */
    public String sendWith(String tool, String dir, String message, String sessionId, String mode, List<String> extraAllow) throws IOException {
        return sendWith(tool, dir, message, sessionId, mode, extraAllow, null);
    }

    public String sendWith(String tool, String dir, String message, String sessionId, String mode, List<String> extraAllow, String model) throws IOException {
        if (tool == null || "claude".equals(tool)) {
            return send(dir, message, sessionId, mode, extraAllow, model);
        }
        if (!AgentEvents.TOOLS.contains(tool)) {
            throw new IllegalArgumentException("모르는 AI 도구예요: " + tool);
        }
        model = checkModel(model);
        if (message == null || message.trim().isEmpty()) {
            throw new IllegalArgumentException("메시지가 비어 있어요");
        }
        if (message.length() > 8000) {
            throw new IllegalArgumentException("메시지가 너무 길어요 (8000자까지)");
        }
        Path project = Paths.get(dir == null ? "" : dir.trim()).toAbsolutePath().normalize();
        if (!Files.isDirectory(project)) {
            throw new IllegalArgumentException("프로젝트 폴더가 없어요: " + project);
        }
        String m = mode == null ? "read" : mode;
        if (!m.matches("read|edit|test")) {
            throw new IllegalArgumentException("권한 단계는 read, edit, test 중 하나예요");
        }
        String path = AlertWatch.withToolPaths(System.getenv("PATH"), env.home());
        String exe = EXE_OVERRIDE.containsKey(tool) ? EXE_OVERRIDE.get(tool) : AlertWatch.resolveExecutable(tool, path);
        ProcessBuilder pb = new ProcessBuilder(AgentEvents.command(tool, exe, m, sessionId, model)).directory(project.toFile());
        pb.environment().putAll(AlertWatch.projectEnv(project));
        pb.environment().put("PATH", path);
        Chat chat = new Chat();
        chat.sessionId = sessionId;
        String id = newId();
        CHATS.put(id, chat);
        add(chat, event("start", AgentEvents.name(tool) + " · 권한: " + label(m) + " · " + project.getFileName()));
        try {
            chat.process = pb.start();
        } catch (IOException e) {
            add(chat, event("error", AgentEvents.name(tool) + "를 실행하지 못했어요 (" + e.getMessage() + "). 설치돼 있는지 확인하세요"));
            chat.done = true;
            return id;
        }
        final StringBuilder err = new StringBuilder();
        Thread errReader = new Thread(() -> drain(chat.process.getErrorStream(), err), "kit-chat-err-" + id);
        errReader.setDaemon(true);
        errReader.start();
        try (java.io.OutputStream in = chat.process.getOutputStream()) {
            in.write(message.trim().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            add(chat, event("error", "메시지를 " + AgentEvents.name(tool) + "에 넘기지 못했어요 (" + e.getMessage() + ")"));
        }
        Thread reader = new Thread(() -> readJsonl(chat, new AgentEvents.Parser(tool), err), "kit-chat-" + id);
        reader.setDaemon(true);
        reader.start();
        return id;
    }

    private void readJsonl(Chat chat, AgentEvents.Parser parser, StringBuilder err) {
        StringBuilder raw = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(chat.process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                JsonNode d = null;
                try {
                    d = line.trim().startsWith("{") ? JSON.readTree(line) : null;
                } catch (IOException ignored) {
                    // JSON이 아닌 줄(경고 등)
                }
                if (d == null || !d.isObject()) {
                    if (raw.length() < 2000 && !line.trim().isEmpty()) {
                        raw.append(line).append('\n');
                    }
                    continue;
                }
                for (Map<String, Object> e : parser.line(d)) {
                    add(chat, e);
                }
                if (parser.sessionId != null) {
                    chat.sessionId = parser.sessionId;
                }
            }
            for (Map<String, Object> e : parser.end()) {
                add(chat, e);
            }
            chat.process.waitFor();
        } catch (IOException | InterruptedException e) {
            add(chat, event("error", "대화가 중간에 끊겼어요: " + e.getMessage()));
        } finally {
            if (!parser.gotResult && !chat.stopped) {
                String out = (raw + "\n" + tail(err, 1500)).trim();
                add(chat, event("error", out.isEmpty() ? "답을 받지 못했어요 (멈췄거나 로그인·사용량 문제일 수 있어요)" : out));
            }
            chat.done = true;
        }
    }

    private static void drain(java.io.InputStream in, StringBuilder buf) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                synchronized (buf) {
                    buf.append(line).append('\n');
                    if (buf.length() > 20000) {
                        buf.delete(0, buf.length() - 10000);
                    }
                }
            }
        } catch (IOException ignored) {
            // 프로세스가 끝나면 닫힌다
        }
    }

    private static String tail(StringBuilder buf, int n) {
        synchronized (buf) {
            return buf.length() > n ? buf.substring(buf.length() - n) : buf.toString();
        }
    }

    private void read(Chat chat) {
        boolean gotResult = false;
        StringBuilder raw = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(chat.process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                JsonNode d;
                try {
                    d = JSON.readTree(line);
                } catch (IOException e) {
                    if (raw.length() < 2000) {
                        raw.append(line).append('\n');
                    }
                    continue;
                }
                if (d == null || !d.isObject()) {
                    continue;
                }
                if (d.hasNonNull("session_id")) {
                    chat.sessionId = d.get("session_id").asText();
                }
                String type = d.path("type").asText();
                if ("assistant".equals(type)) {
                    for (JsonNode c : d.path("message").path("content")) {
                        if ("text".equals(c.path("type").asText()) && !c.path("text").asText().trim().isEmpty()) {
                            add(chat, event("text", c.path("text").asText()));
                        } else if ("tool_use".equals(c.path("type").asText())) {
                            add(chat, event("tool", describe(c.path("name").asText(), c.path("input"))));
                        }
                    }
                } else if ("user".equals(type)) {
                    for (JsonNode c : d.path("message").path("content")) {
                        if (c.path("is_error").asBoolean(false)) {
                            String msg = c.path("content").isTextual() ? c.path("content").asText() : c.path("content").toString();
                            add(chat, event("denied", deniedText(msg)));
                        }
                    }
                } else if ("result".equals(type)) {
                    gotResult = true;
                    Map<String, Object> e = event("result", d.path("result").asText(""));
                    e.put("cost", d.path("total_cost_usd").asDouble(0));
                    e.put("turns", d.path("num_turns").asInt(0));
                    List<String> denials = new ArrayList<String>();
                    List<String> rules = new ArrayList<String>();
                    for (JsonNode p : d.path("permission_denials")) {
                        denials.add(describe(p.path("tool_name").asText(), p.path("tool_input")));
                        for (String rule : allowRules(p.path("tool_name").asText(), p.path("tool_input"))) {
                            if (!rules.contains(rule)) {
                                rules.add(rule);
                            }
                        }
                    }
                    e.put("denials", denials);
                    e.put("rules", rules);
                    e.put("ok", !d.path("is_error").asBoolean(false));
                    add(chat, e);
                }
            }
            chat.process.waitFor();
        } catch (IOException | InterruptedException e) {
            add(chat, event("error", "대화가 중간에 끊겼어요: " + e.getMessage()));
        } finally {
            if (!gotResult && !chat.stopped) {
                String out = raw.toString().trim();
                add(chat, event("error", out.isEmpty() ? "답을 받지 못했어요 (멈췄거나 로그인·사용량 문제일 수 있어요)" : out));
            }
            chat.done = true;
        }
    }

    /** 어느 단계에서도 열지 않는 명령 (막는 목록과 같은 것) */
    private static final java.util.regex.Pattern NEVER = java.util.regex.Pattern.compile(
            "^(git\\s+push|git\\s+reset\\s+--hard|rm|sudo|curl|wget)(\\s|$)");

    /** 어느 단계에서나 이미 열려 있는 명령: 허용 버튼을 따로 보여 줄 필요가 없다 */
    private static final java.util.regex.Pattern BASE_ALLOWED = java.util.regex.Pattern.compile(
            "^(head|tail|wc|ls|date|git\\s+(log|show|diff|status))\\s");
    /** Claude Code는 규칙을 맞출 때 출력 돌리기(2>&1, >/dev/null)를 빼고 본다 */
    private static final java.util.regex.Pattern REDIRECT = java.util.regex.Pattern.compile(
            "\\s+\\d?(>&\\d|>>?\\s*/dev/null)(?=\\s|$)");

    /**
     * 막힌 Bash 명령을 "그 명령 그대로만" 허용하는 규칙으로 바꾼다. 파이프·&&·; 로 이은 명령은 Claude가 하나씩 검사하므로 나눠서 만든다.
     * 괄호 묶음은 풀고 출력 돌리기는 뺀다: 그대로 두면 버튼을 눌러도 다음 실행에서 같은 명령이 또 막힌다.
     * cd는 프로젝트 안이면 Claude가 스스로 허용하므로 만들지 않는다.
     * 파일 수정처럼 명령이 아닌 도구는 권한 단계를 올려야 하므로 만들지 않는다
     */
    static List<String> allowRules(String tool, JsonNode input) {
        List<String> out = new ArrayList<String>();
        if (!"Bash".equals(tool)) {
            return out;
        }
        String cmd = input.path("command").asText("").trim();
        if (cmd.isEmpty() || cmd.length() > 400 || cmd.contains("\n")) {
            return out;
        }
        for (String raw : splitCommand(cmd)) {
            String part = raw.trim();
            while (part.startsWith("(")) {
                part = part.substring(1).trim();
            }
            while (part.endsWith(")") && !part.contains("(")) {
                part = part.substring(0, part.length() - 1).trim();
            }
            part = REDIRECT.matcher(part).replaceAll("").trim();
            if (part.isEmpty() || part.matches("cd(\\s.*)?") || BASE_ALLOWED.matcher(part).find()) {
                continue;
            }
            String r = "Bash(" + part + ")";
            if (isAllowRule(r) && !out.contains(r)) {
                out.add(r);
            }
        }
        return out;
    }

    /** ||, &&, ;, | 로 나눈다. 따옴표 안(awk '{a;b}' 등)은 나누지 않는다 */
    static List<String> splitCommand(String cmd) {
        List<String> parts = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (quote != 0) {
                cur.append(c);
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                cur.append(c);
            } else if (c == ';' || c == '|' || (c == '&' && i + 1 < cmd.length() && cmd.charAt(i + 1) == '&' && (i == 0 || cmd.charAt(i - 1) != '>'))) {
                if (c != ';' && i + 1 < cmd.length() && cmd.charAt(i + 1) == c) {
                    i++;
                }
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        return parts;
    }

    /** 화면에서 받은 허용 규칙이 안전한 모양인지: Bash(명령) 하나, 쉼표·줄바꿈·와일드카드 없음(목록이 쉼표로 나뉜다), 막는 명령 아님 */
    static boolean isAllowRule(String r) {
        if (r.length() > 410 || !r.startsWith("Bash(") || !r.endsWith(")") || r.contains(",") || r.contains("\n") || r.contains("\r")) {
            return false;
        }
        String c = r.substring(5, r.length() - 1).trim();
        // 괄호가 들어가면 규칙 문법(Bash(...))과 섞여 뜻이 달라질 수 있다
        return !c.isEmpty() && !c.contains("*") && !c.contains("(") && !c.contains(")") && !NEVER.matcher(c).find();
    }

    /** 도구 오류 메시지: 권한 거부는 한국어 한 줄로, 그 밖의 오류는 앞부분만 */
    static String deniedText(String msg) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:Permission to use|requested permissions to use) ([A-Za-z]+)").matcher(msg);
        if (m.find()) {
            return "권한이 없어 막았어요: " + m.group(1) + " (위에서 권한 단계를 올리면 허용돼요)";
        }
        return msg.length() > 300 ? msg.substring(0, 300) + "…" : msg;
    }

    /** 도구 사용을 사람이 읽는 한 줄로 */
    static String describe(String name, JsonNode input) {
        switch (name) {
            case "Read":
                return "파일 읽음: " + input.path("file_path").asText();
            case "Edit":
            case "Write":
            case "NotebookEdit":
                return "파일 수정: " + input.path("file_path").asText(input.path("notebook_path").asText());
            case "Bash":
                return "명령 실행: " + input.path("command").asText();
            case "Grep":
                return "검색: " + input.path("pattern").asText();
            case "Glob":
                return "파일 찾기: " + input.path("pattern").asText();
            case "Skill":
                return "팀 스킬 사용: " + input.path("skill").asText(input.path("command").asText());
            default:
                StringBuilder sb = new StringBuilder(name);
                Iterator<String> it = input.fieldNames();
                if (it.hasNext()) {
                    String f = it.next();
                    String v = input.path(f).asText();
                    sb.append(": ").append(v.length() > 80 ? v.substring(0, 80) + "…" : v);
                }
                return sb.toString();
        }
    }

    /** from번째 이후의 새 진행 과정 */
    public static Map<String, Object> poll(String id, int from) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        Chat chat = CHATS.get(id);
        if (chat == null) {
            out.put("error", "없는 대화예요");
            out.put("done", true);
            return out;
        }
        synchronized (chat.events) {
            int start = Math.max(0, Math.min(from, chat.events.size()));
            out.put("events", new ArrayList<Map<String, Object>>(chat.events.subList(start, chat.events.size())));
            out.put("next", chat.events.size());
        }
        out.put("done", chat.done);
        out.put("sessionId", chat.sessionId);
        return out;
    }

    public static boolean stop(String id) {
        Chat chat = CHATS.get(id);
        if (chat == null || chat.process == null) {
            return false;
        }
        chat.stopped = true;
        killTree(chat.process);
        add(chat, event("error", "멈췄어요"));
        return true;
    }

    /**
     * 자식 프로세스까지 끈다. Windows의 codex·gemini는 npm 바로가기(cmd.exe → node)라 바깥 cmd만 끄면 AI가 계속 돈다.
     * Java 9+의 ProcessHandle을 쓰고, Java 8에서는 바깥 프로세스만 끈다
     */
    static void killTree(Process p) {
        try {
            Class<?> handle = Class.forName("java.lang.ProcessHandle");
            java.lang.reflect.Method kill = handle.getMethod("destroyForcibly");
            Object kids = Process.class.getMethod("descendants").invoke(p);
            List<Object> all = new ArrayList<Object>();
            ((java.util.stream.Stream<?>) kids).forEach(all::add);
            for (Object h : all) {
                try {
                    kill.invoke(h);
                } catch (ReflectiveOperationException ignored) {
                    // 이미 끝난 프로세스
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Java 8
        }
        p.destroy();
    }

    private static void add(Chat chat, Map<String, Object> e) {
        synchronized (chat.events) {
            chat.events.add(e);
        }
    }

    private static Map<String, Object> event(String kind, String text) {
        Map<String, Object> e = new LinkedHashMap<String, Object>();
        e.put("kind", kind);
        e.put("text", text);
        return e;
    }

    static String label(String mode) {
        return "edit".equals(mode) ? "파일 수정 허용" : "test".equals(mode) ? "파일 수정·테스트 실행 허용" : "읽기만";
    }

    private static String newId() {
        byte[] b = new byte[8];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }
}
