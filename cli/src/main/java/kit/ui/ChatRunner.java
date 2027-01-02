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
 * 권한은 Claude Code 앱처럼 실행 도중에 묻는다: 표준 입출력을 stream-json으로 열고(--permission-prompt-tool stdio)
 * 허용 목록 밖의 도구를 쓰려 하면 Claude가 묻는 질문(can_use_tool)을 화면에 띄워 사람이 답할 때까지 기다린다.
 * 허용·막는 목록은 명령줄이 아니라 설정 파일(--settings)로 넘긴다: Windows의 claude.cmd는 cmd.exe를 거쳐서
 * 따옴표·경로가 든 규칙이 인자로 들어가면 명령이 깨진다.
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

    /** 세션에서 모델을 고르지 않았으면 AI 설정에서 정한 기본 모델 */
    private String orDefault(String model, String tool) {
        return model.isEmpty() ? AgentNames.model(env, tool) : model;
    }

    public static final class Chat {
        final List<Map<String, Object>> events = new ArrayList<Map<String, Object>>();
        volatile boolean done;
        volatile String sessionId;
        volatile Process process;
        volatile boolean stopped;   // 사람이 멈췄으면 "답을 받지 못했어요"를 덧붙이지 않는다
        /** 화면이 권한 질문에 답할 수 있는지. 아니면(대화 화면) 허용 목록 밖은 바로 거절한다 */
        volatile boolean interactive;
        /** "모두 허용": 막는 목록(NEVER)이 아니면 묻지 않고 허용한다 */
        volatile boolean allowAll;
        java.io.OutputStream stdin;
        /** 이 메시지를 처리하는 Claude 프로세스 (대화 동안 이어 쓴다) */
        volatile Live live;
        volatile boolean gotResult;
        /** 답을 기다리는 권한 질문: request id → 도구 입력 */
        final Map<String, JsonNode> pending = new LinkedHashMap<String, JsonNode>();
        final Map<String, List<String>> pendingRules = new LinkedHashMap<String, List<String>>();
        /** 이 실행 동안 "항상 허용"한 명령 */
        final List<String> always = new ArrayList<String>();
    }

    /**
     * 대화 동안 살려 두는 Claude 프로세스. 메시지마다 새로 띄우면 시작·--resume에 1~2초가 더 든다 (Haiku 짧은 답: 새 프로세스 2.2초, 이어 쓰기 0.95초).
     * 답이 끝나면 입력을 닫지 않고 기다렸다가 같은 대화의 다음 메시지를 받는다. 폴더·모델·권한 단계가 바뀌거나 오래 쉬면 끈다
     */
    static final class Live {
        Process process;
        java.io.OutputStream stdin;
        Path settings;
        Path guide;
        String sig;
        /** 권한 파일에 들어간 추가 허용 규칙 + 실행 중 "항상 허용"한 규칙. 이 안의 규칙만 요청하면 그대로 이어 쓴다 */
        final java.util.Set<String> allowed = new java.util.HashSet<String>();
        final List<String> always = new ArrayList<String>();
        volatile Chat current;
        volatile String sessionId;
        volatile long idleSince;
        final StringBuilder raw = new StringBuilder();
    }

    /** 대화(session id) → 쉬고 있는 프로세스 */
    static final Map<String, Live> LIVE = new ConcurrentHashMap<String, Live>();
    static long idleMs = 10 * 60_000L;
    static final int MAX_LIVE = 6;
    private static volatile boolean reaperOn;

    /** 이어 쓸 프로세스를 꺼낸다. 조건이 바뀌었으면 끄고 null (새로 띄워 --resume으로 잇는다) */
    static Live takeLive(String sessionId, String sig, List<String> extra) {
        if (sessionId == null) {
            return null;
        }
        synchronized (LIVE) {
            Live l = LIVE.get(sessionId);
            if (l == null || l.current != null) {
                return null;
            }
            boolean same = l.process.isAlive() && l.sig.equals(sig);
            if (same && extra != null) {
                for (String r : extra) {
                    if (r != null && isAllowRule(r) && !l.allowed.contains(r)) {
                        same = false;   // 권한 파일에 없는 규칙: 새 권한 파일로 다시 띄운다
                        break;
                    }
                }
            }
            if (!same) {
                LIVE.remove(sessionId, l);
                killTree(l.process);
                return null;
            }
            return l;
        }
    }

    /** 답이 끝난 프로세스를 쉬게 둔다. 너무 많으면 가장 오래 쉰 것부터 끈다 */
    private static void park(Live l) {
        l.idleSince = System.currentTimeMillis();
        if (l.sessionId == null || !l.process.isAlive()) {
            return;
        }
        synchronized (LIVE) {
            Live old = LIVE.put(l.sessionId, l);
            if (old != null && old != l) {
                killTree(old.process);
            }
            while (LIVE.size() > MAX_LIVE) {
                Live oldest = null;
                for (Live x : LIVE.values()) {
                    if (x.current == null && (oldest == null || x.idleSince < oldest.idleSince)) {
                        oldest = x;
                    }
                }
                if (oldest == null) {
                    break;
                }
                LIVE.remove(oldest.sessionId, oldest);
                killTree(oldest.process);
            }
        }
        startReaper();
    }

    /** 오래 쉰 프로세스를 끈다. 화면을 끄면 남은 프로세스도 함께 끈다 */
    private static synchronized void startReaper() {
        if (reaperOn) {
            return;
        }
        reaperOn = true;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException e) {
                    return;
                }
                reapIdle(System.currentTimeMillis());
            }
        }, "kit-chat-reaper");
        t.setDaemon(true);
        t.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (Live l : LIVE.values()) {
                killTree(l.process);
            }
        }));
    }

    static void reapIdle(long now) {
        synchronized (LIVE) {
            for (Live l : new ArrayList<Live>(LIVE.values())) {
                if (l.current == null && now - l.idleSince > idleMs) {
                    LIVE.remove(l.sessionId, l);
                    killTree(l.process);
                }
            }
        }
    }

    /** 태스크는 사람 없이 한 번에 끝까지 가므로 구현·테스트·수정을 돌 만큼 넉넉히 둔다 */
    static final String MAX_TURNS = "100";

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
        // Agent(하위 에이전트)도 같은 허용·막는 목록으로 검사되므로 열어도 권한이 넓어지지 않는다
        List<String> allowed = new ArrayList<String>(Arrays.asList(
                "Read", "Grep", "Glob", "Skill", "TodoWrite", "Agent", "Task",
                "Bash(git log *)", "Bash(git show *)", "Bash(git diff *)", "Bash(git status*)", "Bash(ls *)", "Bash(date *)",
                "Bash(head *)", "Bash(tail *)", "Bash(wc *)",
                "Bash(git blame *)", "Bash(git grep *)", "Bash(git ls-files*)", "Bash(git branch --show-current)", "Bash(git rev-parse *)",
                "Bash(pwd)", "Bash(which *)"));
        // 스킬 스크립트: AI가 쓰는 경로 표기(~, 슬래시·역슬래시)와 Windows의 python이 여러 가지라 모두 연다
        for (String dir : new java.util.LinkedHashSet<String>(Arrays.asList(skills, skills.replace('\\', '/'), "~/.claude/skills"))) {
            for (String run : Arrays.asList("bash", "python3", "python")) {
                allowed.add("Bash(" + run + " " + dir + "/*)");
            }
        }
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
                "Bash(curl *)", "Bash(wget *)");   // 웹 검색·페이지 읽기(WebSearch·WebFetch)는 막지 않고 화면에서 묻는다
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
        return send(dir, message, sessionId, mode, extraAllow, model, false);
    }

    /** interactive: 권한 질문을 화면이 받아 사람에게 묻는다 (태스크). 아니면 허용 목록 밖은 바로 거절한다 */
    public String send(String dir, String message, String sessionId, String mode, List<String> extraAllow, String model, boolean interactive) throws IOException {
        model = orDefault(checkModel(model), "claude");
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
        if (!m.matches(MODES)) {
            throw new IllegalArgumentException("권한 단계는 read, edit, test, all 중 하나예요");
        }
        String sig = project + "|" + model + "|" + m;
        Live reuse = takeLive(sessionId, sig, extraAllow);
        if (reuse != null) {
            return sendTo(reuse, project, message, sessionId, m, interactive);
        }
        String path = AlertWatch.withToolPaths(System.getenv("PATH"), env.home());
        String exe = claudeOverride != null ? claudeOverride : AlertWatch.resolveExecutable("claude", path);
        String[] t = tools(m, extraAllow);
        Path settings = writeSettings(t);
        // 메시지·권한 답은 인자가 아니라 표준 입력(stream-json)으로 넘긴다: Windows의 claude.cmd는 cmd.exe를 거쳐
        // 여러 줄 인자가 첫 줄에서 잘리고, & 같은 문자가 명령으로 해석될 수 있다
        List<String> cmd = new ArrayList<String>(Arrays.asList(exe, "-p",
                "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--max-turns", MAX_TURNS,
                "--permission-prompt-tool", "stdio", "--settings", settings.toString()));
        // 화면 대화용 작업·답 쓰기 지침. 여러 줄이라 인자가 아니라 파일로 넘긴다 (cmd.exe가 여러 줄 인자를 자른다)
        Path guide = writeGuide();
        if (guide != null) {
            cmd.add("--append-system-prompt-file");
            cmd.add(guide.toString());
        }
        if ("edit".equals(m) || "test".equals(m)) {
            cmd.add("--permission-mode");
            cmd.add("acceptEdits");   // 작업 폴더 안 파일 수정은 묻지 않는다 (Claude Code의 "편집 자동 허용")
        }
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
        Chat chat = newChat(sessionId, m, interactive);
        String id = register(chat, project, m);
        Live live = new Live();
        live.settings = settings;
        live.guide = guide;
        live.sig = sig;
        live.sessionId = sessionId;
        if (extraAllow != null) {
            for (String r : extraAllow) {
                if (r != null && isAllowRule(r)) {
                    live.allowed.add(r);
                }
            }
        }
        try {
            live.process = pb.start();
        } catch (IOException e) {
            add(chat, event("error", "Claude Code를 실행하지 못했어요 (" + e.getMessage() + "). Claude Code가 설치돼 있는지 확인하세요"));
            chat.done = true;
            deleteQuietly(settings);
            deleteQuietly(guide);
            return id;
        }
        live.stdin = live.process.getOutputStream();
        attach(live, chat);
        writeUser(chat, message);
        Thread reader = new Thread(() -> read(live), "kit-chat-" + id);
        reader.setDaemon(true);
        reader.start();
        return id;
    }

    /** 쉬고 있던 프로세스에 다음 메시지를 보낸다 */
    private String sendTo(Live live, Path project, String message, String sessionId, String m, boolean interactive) {
        Chat chat = newChat(sessionId, m, interactive);
        String id = register(chat, project, m);
        attach(live, chat);
        writeUser(chat, message);
        return id;
    }

    private static Chat newChat(String sessionId, String m, boolean interactive) {
        Chat chat = new Chat();
        chat.sessionId = sessionId;
        chat.interactive = interactive;
        chat.allowAll = "all".equals(m);
        return chat;
    }

    private static String register(Chat chat, Path project, String m) {
        String id = newId();
        CHATS.put(id, chat);
        add(chat, event("start", "권한: " + label(m) + " · " + project.getFileName()));
        return id;
    }

    private static void attach(Live live, Chat chat) {
        chat.live = live;
        chat.process = live.process;
        chat.stdin = live.stdin;
        synchronized (live.always) {
            chat.always.addAll(live.always);
        }
        live.current = chat;
    }

    private static void writeUser(Chat chat, String message) {
        Map<String, Object> user = new LinkedHashMap<String, Object>();
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("role", "user");
        msg.put("content", message.trim());
        user.put("type", "user");
        user.put("message", msg);
        user.put("parent_tool_use_id", null);
        user.put("session_id", "");
        if (!writeLine(chat, user)) {
            add(chat, event("error", "메시지를 Claude Code에 넘기지 못했어요"));
        }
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
        return sendWith(tool, dir, message, sessionId, mode, extraAllow, model, false);
    }

    public String sendWith(String tool, String dir, String message, String sessionId, String mode, List<String> extraAllow, String model, boolean interactive) throws IOException {
        if (tool == null || "claude".equals(tool)) {
            return send(dir, message, sessionId, mode, extraAllow, model, interactive);
        }
        if (!AgentEvents.TOOLS.contains(tool)) {
            throw new IllegalArgumentException("모르는 AI 도구예요: " + tool);
        }
        model = orDefault(checkModel(model), tool);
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
        if (!m.matches(MODES)) {
            throw new IllegalArgumentException("권한 단계는 read, edit, test, all 중 하나예요");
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
        add(chat, event("start", AgentEvents.name(tool) + " · 권한: " + ("read".equals(m) ? "읽기만" : label(m)) + " · " + project.getFileName()));   // 실행 중에 묻지 못하는 도구
        try {
            chat.process = pb.start();
        } catch (IOException e) {
            String msg = String.valueOf(e.getMessage());
            boolean missing = msg.contains("error=2") || msg.contains("No such file") || msg.contains("CreateProcess error=2");
            add(chat, event("error", missing
                    ? AgentEvents.name(tool) + " CLI가 이 PC에 설치돼 있지 않아요. 설치한 뒤 다시 보내거나 다른 AI를 골라 주세요"
                    + ("codex".equals(tool) ? " (설치: npm install -g @openai/codex, 그다음 codex login)" : "gemini".equals(tool) ? " (설치: npm install -g @google/gemini-cli)" : "")
                    : AgentEvents.name(tool) + "를 실행하지 못했어요 (" + msg + ")"));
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

    /** 프로세스 하나의 출력을 끝까지 읽는다. 줄마다 지금 메시지(current)에 쌓고, 답(result)이 오면 그 메시지를 끝내고 프로세스는 쉬게 둔다 */
    private void read(Live live) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(live.process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                JsonNode d;
                try {
                    d = JSON.readTree(line);
                } catch (IOException e) {
                    if (live.raw.length() < 2000) {
                        live.raw.append(line).append('\n');
                    }
                    continue;
                }
                if (d == null || !d.isObject()) {
                    continue;
                }
                Chat chat = live.current;
                if (chat == null) {
                    continue;   // 쉬는 동안 온 줄(시스템 알림 등)
                }
                String type = d.path("type").asText();
                if ("control_request".equals(type)) {
                    control(chat, d);
                    continue;
                }
                if (d.hasNonNull("session_id")) {
                    chat.sessionId = d.get("session_id").asText();
                    live.sessionId = chat.sessionId;
                }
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
                    chat.gotResult = true;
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
                    String limit = isLimit(d.path("api_error").asText("") + " " + d.path("api_error_type").asText("") + " " + d.path("result").asText(""))
                            ? d.path("result").asText("사용량 한도에 걸렸어요") : null;
                    if (limit != null) {
                        e.put("limit", limit);
                    }
                    add(chat, e);
                    finishChat(live, chat, false);
                    if (limit != null) {
                        killTree(live.process);   // 한도에 걸린 대화는 이어 쓰지 않는다
                    } else {
                        park(live);   // 끝났다고 알리기 전에 쉬게 둬야 바로 온 다음 메시지가 이 프로세스를 찾는다
                    }
                    chat.done = true;
                }
            }
            live.process.waitFor();
        } catch (IOException | InterruptedException e) {
            Chat chat = live.current;
            if (chat != null) {
                add(chat, event("error", "대화가 중간에 끊겼어요: " + e.getMessage()));
            }
        } finally {
            Chat chat = live.current;
            if (chat != null) {
                if (!chat.gotResult && !chat.stopped) {
                    String out = live.raw.toString().trim();
                    add(chat, event("error", out.isEmpty() ? "답을 받지 못했어요 (멈췄거나 로그인·사용량 문제일 수 있어요)" : out));
                }
                finishChat(live, chat, true);
            }
            if (live.sessionId != null) {
                LIVE.remove(live.sessionId, live);
            }
            synchronized (live) {
                if (live.stdin != null) {
                    try {
                        live.stdin.close();
                    } catch (IOException ignored) {
                        // 이미 끝남
                    }
                }
            }
            deleteQuietly(live.settings);
            deleteQuietly(live.guide);
        }
    }

    /** 메시지 하나를 끝낸다: 기다리던 권한 질문을 비우고, 이 메시지에서 "항상 허용"한 규칙은 프로세스에 남겨 다음 메시지도 묻지 않는다 */
    private static void finishChat(Live live, Chat chat, boolean done) {
        synchronized (chat.pending) {
            chat.pending.clear();
            chat.pendingRules.clear();
        }
        synchronized (live.always) {
            for (String r : chat.always) {
                if (!live.always.contains(r)) {
                    live.always.add(r);
                }
                live.allowed.add(r);
            }
        }
        synchronized (chat) {
            chat.stdin = null;   // 끝난 메시지로는 더 쓰지 않는다 (프로세스 입력은 다음 메시지가 쓴다)
        }
        if (live.current == chat) {
            live.current = null;
        }
        if (done) {
            chat.done = true;
        }
    }

    static final String MODES = "read|edit|test|all";

    /** 사용량 한도(5시간·주간)에 걸린 답인지. 이때는 실패가 아니라 "한도가 풀리면 이어 하기"로 보여 준다 */
    static boolean isLimit(String text) {
        return text != null && java.util.regex.Pattern.compile(
                "(?i)usage_limit|usage limit|hit your .{0,20}limit|rate_limit_error|limit reached|out of usage|quota exceeded|사용량 한도").matcher(text).find();
    }

    private Path writeSettings(String[] t) throws IOException {
        Map<String, Object> perms = new LinkedHashMap<String, Object>();
        perms.put("allow", Arrays.asList(t[0].split(",")));
        perms.put("deny", Arrays.asList(t[1].split(",")));
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("permissions", perms);
        Path f = Files.createTempFile("kit-perm-", ".json");
        Files.write(f, JSON.writeValueAsBytes(root));
        f.toFile().deleteOnExit();
        return f;
    }

    /** jar 안의 지침을 임시 파일로 꺼낸다. 없으면(테스트 빌드 등) 지침 없이 실행한다 */
    static Path writeGuide() {
        try (java.io.InputStream in = ChatRunner.class.getResourceAsStream("/prompts/chat-guide.md")) {
            if (in == null) {
                return null;
            }
            Path f = Files.createTempFile("kit-guide-", ".md");
            Files.copy(in, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            f.toFile().deleteOnExit();
            return f;
        } catch (IOException e) {
            return null;
        }
    }

    private static void deleteQuietly(Path f) {
        try {
            if (f != null) {
                Files.deleteIfExists(f);
            }
        } catch (IOException ignored) {
            // 임시 파일: 종료할 때 다시 지운다
        }
    }

    private static boolean writeLine(Chat chat, Object o) {
        synchronized (chat) {
            if (chat.stdin == null) {
                return false;
            }
            try {
                chat.stdin.write(JSON.writeValueAsBytes(o));
                chat.stdin.write('\n');
                chat.stdin.flush();
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }

    /** Claude가 실행 중에 보낸 요청. can_use_tool(권한 질문)만 사람에게 묻고, 그 밖의 요청은 그냥 받았다고 답한다 */
    private void control(Chat chat, JsonNode d) {
        String req = d.path("request_id").asText("");
        JsonNode r = d.path("request");
        if (!"can_use_tool".equals(r.path("subtype").asText())) {
            respond(chat, req, null);
            return;
        }
        String tool = r.path("tool_name").asText("");
        JsonNode input = r.path("input");
        List<String> rules = allowRules(tool, input);
        if (chat.allowAll && !never(tool, input) || !rules.isEmpty() && chat.always.containsAll(rules)) {
            respond(chat, req, allow(input));
            add(chat, event("tool", "자동 허용: " + describe(tool, input)));
            return;
        }
        if (!chat.interactive) {
            respond(chat, req, deny("이 화면에서는 허용하지 않은 작업이에요. 다른 방법으로 하거나, 무엇이 필요한지 답에 적으세요."));
            add(chat, event("denied", "권한이 없어 막았어요: " + describe(tool, input)));
            return;
        }
        synchronized (chat.pending) {
            chat.pending.put(req, input);
            chat.pendingRules.put(req, rules);
        }
        Map<String, Object> e = event("perm", describe(tool, input));
        e.put("req", req);
        e.put("tool", tool);
        String why = r.path("description").asText(input.path("description").asText(""));
        if (!why.isEmpty()) {
            e.put("why", why.length() > 200 ? why.substring(0, 200) + "…" : why);
        }
        e.put("always", rules.isEmpty() ? null : alwaysLabel(rules));
        add(chat, e);
    }

    /** "항상 허용" 버튼에 보일 말: 명령 그대로 (여러 개면 첫째 외 n개) */
    private static String alwaysLabel(List<String> rules) {
        String first = rules.get(0);
        if (WEB_SEARCH.equals(first)) {
            return "웹 검색";
        }
        if (first.startsWith(WEB_FETCH)) {
            return first.substring(WEB_FETCH.length(), first.length() - 1) + " 사이트 읽기";
        }
        first = first.substring(5, first.length() - 1);
        return rules.size() == 1 ? first : first + " 외 " + (rules.size() - 1) + "개";
    }

    /** 어느 단계에서도 열지 않는 명령이 섞였는지 ("모두 허용"이어도 묻는다) */
    private static boolean never(String tool, JsonNode input) {
        if (!"Bash".equals(tool)) {
            return false;
        }
        for (String part : splitCommand(input.path("command").asText(""))) {
            if (NEVER.matcher(part.trim().replaceAll("^\\(+", "").trim()).find()) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> allow(JsonNode input) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("behavior", "allow");
        m.put("updatedInput", input);
        return m;
    }

    private static Map<String, Object> deny(String why) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("behavior", "deny");
        m.put("message", why);
        return m;
    }

    private static void respond(Chat chat, String req, Map<String, Object> answer) {
        Map<String, Object> inner = new LinkedHashMap<String, Object>();
        inner.put("subtype", "success");
        inner.put("request_id", req);
        inner.put("response", answer == null ? new LinkedHashMap<String, Object>() : answer);
        Map<String, Object> o = new LinkedHashMap<String, Object>();
        o.put("type", "control_response");
        o.put("response", inner);
        writeLine(chat, o);
    }

    /**
     * 화면의 권한 질문에 답한다. decision: allow(이번만) · always(이 명령은 앞으로 묻지 않기) · deny.
     * 돌려주는 것은 always일 때 기억할 규칙 (그 밖에는 빈 목록)
     */
    public static List<String> answer(String id, String req, String decision) {
        Chat chat = CHATS.get(id);
        if (chat == null || chat.done) {
            throw new IllegalArgumentException("이미 끝난 실행이에요");
        }
        JsonNode input;
        List<String> rules;
        synchronized (chat.pending) {
            input = chat.pending.remove(req);
            rules = chat.pendingRules.remove(req);
        }
        if (input == null) {
            throw new IllegalArgumentException("이미 답한 질문이에요");
        }
        boolean ok = "allow".equals(decision) || "always".equals(decision);
        respond(chat, req, ok ? allow(input) : deny("사람이 허용하지 않았어요. 이 작업 없이 할 수 있는 방법이 있으면 그렇게 하고, 없으면 멈추고 왜 필요한지 짧게 말하세요."));
        List<String> keep = new ArrayList<String>();
        if ("always".equals(decision) && rules != null) {
            keep.addAll(rules);
            chat.always.addAll(rules);
        }
        Map<String, Object> e = event("permdone", ok ? ("always".equals(decision) ? "항상 허용했어요" : "허용했어요") : "거절했어요");
        e.put("req", req);
        e.put("ok", ok);
        add(chat, e);
        return keep;
    }

    /** 실행 중에 "모두 허용"으로 바꾸면 기다리던 질문도 함께 허용한다 (막는 명령은 그대로 묻는다) */
    public static void allowAll(String id, boolean on) {
        Chat chat = CHATS.get(id);
        if (chat == null) {
            return;
        }
        chat.allowAll = on;
        if (!on) {
            return;
        }
        List<String> reqs;
        synchronized (chat.pending) {
            reqs = new ArrayList<String>(chat.pending.keySet());
        }
        for (String req : reqs) {
            JsonNode in = chat.pending.get(req);
            if (in != null && !never(in.has("command") ? "Bash" : "", in)) {
                try {
                    answer(id, req, "allow");
                } catch (IllegalArgumentException ignored) {
                    // 그사이 답함
                }
            }
        }
    }

    static final int MAX_RULE = 2000;

    /** 어느 단계에서도 열지 않는 명령 (막는 목록과 같은 것) */
    private static final java.util.regex.Pattern NEVER = java.util.regex.Pattern.compile(
            "^(git\\s+push|git\\s+reset\\s+--hard|rm|sudo|curl|wget)(\\s|$)");

    /** 어느 단계에서나 이미 열려 있는 명령: 허용 버튼을 따로 보여 줄 필요가 없다 */
    private static final java.util.regex.Pattern BASE_ALLOWED = java.util.regex.Pattern.compile(
            "^(head|tail|wc|ls|date|which|git\\s+(log|show|diff|status|blame|grep|ls-files|rev-parse))\\s");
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
        if ("WebSearch".equals(tool)) {
            out.add(WEB_SEARCH);
            return out;
        }
        if ("WebFetch".equals(tool)) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^https?://([^/?#:@]+)").matcher(input.path("url").asText("").trim());
            if (m.find() && isAllowRule(WEB_FETCH + m.group(1).toLowerCase() + ")")) {
                out.add(WEB_FETCH + m.group(1).toLowerCase() + ")");   // 사이트 단위: 같은 사이트의 다른 문서는 다시 묻지 않는다
            }
            return out;
        }
        if (!"Bash".equals(tool)) {
            return out;
        }
        String cmd = input.path("command").asText("").trim();
        // 파일 여러 개를 고르는 git add 처럼 긴 명령도 막힐 수 있다. 너무 짧게 자르면 허용 버튼 없이 막힌 채로 끝난다
        if (cmd.isEmpty() || cmd.length() > MAX_RULE || cmd.contains("\n")) {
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

    static final String WEB_SEARCH = "WebSearch";
    static final String WEB_FETCH = "WebFetch(domain:";

    /** 화면에서 받은 허용 규칙이 안전한 모양인지: Bash(명령) 하나, 쉼표·줄바꿈·와일드카드 없음(목록이 쉼표로 나뉜다), 막는 명령 아님.
     *  웹은 WebSearch, 사이트 하나(WebFetch(domain:호스트))만 */
    static boolean isAllowRule(String r) {
        if (WEB_SEARCH.equals(r)) {
            return true;
        }
        if (r.startsWith(WEB_FETCH)) {
            return r.length() <= 120 && r.matches("WebFetch\\(domain:[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+\\)");
        }
        if (r.length() > MAX_RULE + 10 || !r.startsWith("Bash(") || !r.endsWith(")") || r.contains(",") || r.contains("\n") || r.contains("\r")) {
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
            case "WebSearch":
                return "웹 검색: " + input.path("query").asText();
            case "WebFetch":
                return "웹 페이지 읽기: " + input.path("url").asText();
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
        return "edit".equals(mode) ? "편집 자동 허용" : "test".equals(mode) ? "편집·테스트 자동 허용" : "all".equals(mode) ? "모두 허용" : "매번 묻기";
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
