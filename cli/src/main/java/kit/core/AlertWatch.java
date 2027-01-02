package kit.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 알림 → 자동 원인 분석 (로드맵 6단계).
 * Grafana·Alertmanager 웹훅을 받아, 같은 알림은 쿨다운 동안 한 번만, 하루 최대 N번까지
 * 프로젝트 폴더에서 claude -p 로 incident-analysis 를 읽기 전용으로 돌리고, 결과를 파일로 남기고 알린다.
 */
public final class AlertWatch {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static final class Alert {
        public String name;
        public String key;
        public String text;
        /** 알림 라벨 project 값 (여러 프로젝트를 함께 받을 때 어느 프로젝트인지). 없으면 null */
        public String project;
    }

    public static final class Options {
        public Path project;
        public int cooldownMinutes = 30;
        public int maxPerDay = 10;
        public boolean dryRun;
        public String claude = "claude";
        public Path slackWebhookFile;
        public boolean desktopNotify = true;
        public int timeoutMinutes = 10;
    }

    private final KitEnv env;
    private final Options o;
    private final Map<String, Long> lastRun = new HashMap<String, Long>();
    private final List<Long> runsToday = new ArrayList<Long>();

    public AlertWatch(KitEnv env, Options o) {
        this.env = env;
        this.o = o;
    }

    public Path alertsDir() {
        return env.kitDir().resolve("alerts");
    }

    /** Grafana(통합 알림)와 Alertmanager 웹훅 형식에서 firing 상태인 알림만 뽑는다 */
    public static List<Alert> parse(String body) throws IOException {
        List<Alert> out = new ArrayList<Alert>();
        JsonNode root = JSON.readTree(body);
        if (root == null) {
            return out;
        }
        for (JsonNode a : root.path("alerts")) {
            String status = a.path("status").asText(root.path("status").asText("firing"));
            if (!"firing".equals(status)) {
                continue;
            }
            Alert al = new Alert();
            al.name = a.path("labels").path("alertname").asText(root.path("title").asText("알림"));
            String proj = a.path("labels").path("project").asText("");
            al.project = proj.isEmpty() ? null : proj;
            String fp = a.path("fingerprint").asText("");
            al.key = fp.isEmpty() ? al.name + a.path("labels").toString() : fp;
            StringBuilder t = new StringBuilder();
            t.append("알림: ").append(al.name).append("\n");
            t.append("시작: ").append(a.path("startsAt").asText("")).append("\n");
            t.append("라벨: ").append(fields(a.path("labels"))).append("\n");
            if (a.path("values").size() > 0) {
                t.append("값: ").append(fields(a.path("values"))).append("\n");
            } else if (!a.path("valueString").asText("").isEmpty()) {
                t.append("값: ").append(a.path("valueString").asText()).append("\n");
            }
            for (Iterator<Map.Entry<String, JsonNode>> it = a.path("annotations").fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                t.append(e.getKey()).append(": ").append(e.getValue().asText()).append("\n");
            }
            al.text = t.toString();
            out.add(al);
        }
        return out;
    }

    private static String fields(JsonNode n) {
        List<String> parts = new ArrayList<String>();
        for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            parts.add(e.getKey() + "=" + e.getValue().asText());
        }
        return String.join(", ", parts);
    }

    /** 돌릴지 판단: 쿨다운, 하루 한도. 돌리면 null, 건너뛰면 이유 */
    public synchronized String admit(Alert a, long now) {
        Long last = lastRun.get(a.key);
        if (last != null && now - last < TimeUnit.MINUTES.toMillis(o.cooldownMinutes)) {
            return "같은 알림을 " + ((now - last) / 60000) + "분 전에 분석함 (쿨다운 " + o.cooldownMinutes + "분)";
        }
        runsToday.removeIf(t -> now - t > TimeUnit.DAYS.toMillis(1));
        if (runsToday.size() >= o.maxPerDay) {
            return "최근 24시간 분석 한도(" + o.maxPerDay + "번)에 도달";
        }
        lastRun.put(a.key, now);
        runsToday.add(now);
        return null;
    }

    /** 사람 없이 돌릴 때 허용하는 도구: 읽기와 팀 스킬의 읽기 전용 스크립트만. 비밀값 파일은 읽기도 막는다 */
    String[] command(String prompt) {
        String skills = env.home().resolve(".claude").resolve("skills").toString();
        String allowed = String.join(",",
                "Read", "Grep", "Glob", "Skill",
                "Bash(python3 " + skills + "/incident-analysis/scripts/prom_query.py *)",
                "Bash(bash " + skills + "/incident-analysis/scripts/db_query.sh *)",
                "Bash(bash " + skills + "/query-analysis/scripts/db_query.sh *)",
                "Bash(git log *)", "Bash(git show *)", "Bash(git diff *)", "Bash(date *)");
        String denied = String.join(",",
                "Edit", "Write", "NotebookEdit", "WebFetch", "WebSearch",
                "Read(**/.env*)", "Read(**/*.cnf)", "Read(**/application-local*)", "Read(**/*secret*)", "Read(**/*.pem)");
        return new String[]{resolveExecutable(o.claude, withToolPaths(System.getenv("PATH"), env.home())), "-p", prompt, "--output-format", "json", "--max-turns", "30",
                "--permission-mode", "dontAsk", "--allowedTools", allowed, "--disallowedTools", denied};
    }

    /**
     * 프로젝트 AGENTS.md 의 "export INCIDENT_DB_…=값", "WATCH_…=값", "PROM_URL=값" 줄을 읽어 환경 변수로 넘긴다.
     * 값은 경로·이름뿐이고(접속 정보 파일 내용은 읽지 않음), 상대 경로는 프로젝트 기준으로 바꾼다.
     */
    public static Map<String, String> projectEnv(Path project) throws IOException {
        Map<String, String> env = new HashMap<String, String>();
        for (String name : new String[]{"AGENTS.md", "CLAUDE.md"}) {
            Path f = project.resolve(name);
            if (!Files.isRegularFile(f)) {
                continue;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?m)(?:^\\s*(?:export\\s+)?|`)(INCIDENT_DB_[A-Z_]+|WATCH_[A-Z0-9_]+|PROM_URL)=([^\\s`#]+)")
                    .matcher(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
            while (m.find()) {
                String v = m.group(2).replaceAll("^[\"']|[\"']$", "");
                if (v.startsWith("(") || v.isEmpty()) {
                    continue;   // "(확인 필요…)" 같은 자리 표시는 건너뜀
                }
                if (m.group(1).equals("INCIDENT_DB_CNF") && v.startsWith("~/")) {
                    v = java.nio.file.Paths.get(System.getProperty("user.home"), v.substring(2)).normalize().toString();   // 스크립트는 ~ 를 풀지 않는다
                } else if (m.group(1).equals("INCIDENT_DB_CNF") && !v.startsWith("/") && !v.matches("^[A-Za-z]:.*")) {
                    v = project.resolve(v).normalize().toString();
                }
                env.putIfAbsent(m.group(1), v);
            }
        }
        // DB 종류를 안 적었으면 빌드 파일에서 찾는다 (MySQL·PostgreSQL 모두 설정 없이 감시되게)
        if (!env.containsKey("INCIDENT_DB_TYPE") && env.keySet().stream().anyMatch(k -> k.startsWith("INCIDENT_DB_"))) {
            String t = DbDetect.detect(project);
            if (t != null) {
                env.put("INCIDENT_DB_TYPE", t);
            }
        }
        return env;
    }

    /** 이름만 주면 PATH(흔한 설치 위치 포함)에서 실행 파일을 찾는다. 못 찾으면 그대로 돌려준다 */
    public static String resolveExecutable(String name, String path) {
        if (name.contains("/") || name.contains("\\")) {
            return name;
        }
        boolean win = java.io.File.pathSeparatorChar == ';';
        // Windows는 PATH 구분자가 ;이고, npm 도구는 claude.cmd처럼 확장자가 붙는다
        String[] exts = win ? new String[]{".exe", ".cmd", ".bat"} : new String[]{""};
        for (String dir : path.split(java.io.File.pathSeparator)) {
            for (String ext : exts) {
                java.io.File f = new java.io.File(dir, name + ext);
                if (!dir.isEmpty() && f.isFile() && f.canExecute()) {
                    return f.getAbsolutePath();
                }
            }
        }
        return name;
    }

    /** 백그라운드·서비스로 띄우면 PATH가 짧아 docker 등을 못 찾는다. 흔한 설치 위치를 뒤에 붙인다 */
    public static String withToolPaths(String path, Path home) {
        String sep = java.io.File.pathSeparator;
        StringBuilder sb = new StringBuilder(path == null ? "/usr/bin:/bin" : path);
        java.util.List<String> extra = new java.util.ArrayList<String>(java.util.Arrays.asList(home.resolve(".docker/bin").toString(),
                "/Applications/Docker.app/Contents/Resources/bin", "/usr/local/bin", "/opt/homebrew/bin",
                home.resolve(".local/bin").toString(), home.resolve(".kit/bin").toString()));
        if (System.getenv("APPDATA") != null) {
            extra.add(java.nio.file.Paths.get(System.getenv("APPDATA"), "npm").toString());   // Windows npm 전역 도구
        }
        for (String e : extra) {
            if (!(sep + sb + sep).contains(sep + e + sep) && Files.isDirectory(java.nio.file.Paths.get(e))) {
                sb.append(sep).append(e);
            }
        }
        return sb.toString();
    }

    static String prompt(Alert a) {
        String now = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX").format(new Date());
        return "(현재 시각: " + now + ")\n\n아래 알림이 방금 왔다. incident-analysis 스킬로 원인을 분석해줘. "
                + "사람이 없는 자동 실행이라 읽기만 하고, 재시작·설정 변경·DB 쓰기는 제안만 해. "
                + "DB·지표 접속 환경 변수(INCIDENT_DB_*, PROM_URL)는 이미 설정돼 있으니 명령 앞에 붙이지 말고 스크립트를 전체 경로로 바로 실행해.\n\n"
                + ALERT_FORMAT + "\n\n" + a.text;
    }

    static final String ALERT_FENCE = "```alert";

    static final String ALERT_FORMAT = "분석을 마치면 답변 맨 끝에 사람에게 보낼 알림을 " + ALERT_FENCE + " 코드 블록으로 붙여. "
            + "줄마다 `항목: 내용` 한 줄씩, 이 순서로 (해당 없는 선택 항목은 줄을 뺀다):\n"
            + "등급: 조치 불필요 / 확인 필요 / 조치 필요 중 하나\n"
            + "제목: 무슨 일인지 25자 이내 (예: 주문 조회가 인덱스를 못 탐)\n"
            + "상황: 언제 무엇이 느려졌는지\n"
            + "원인: 왜 그런지\n"
            + "영향: 사용자·서비스에 미친 영향 (없으면 없음)\n"
            + "할 일: 사람이 할 일 (없으면 없음. DB 변경·재시작은 끝에 '승인 필요')\n"
            + "수치: 핵심 숫자 2~3개를 ' · '로 이어서, 단위 포함 (선택)\n"
            + "위치: API·메서드·파일:줄 (선택)\n"
            + "확인 못 함: 확인하지 못한 것 (선택)\n"
            + "쓰는 법: 해요체로, 한 줄에 한 가지만 60자 이내로, 처음 보는 팀원도 바로 이해할 쉬운 말로 쓴다. "
            + "전문 용어는 꼭 필요할 때만 쓰고 괄호 풀이는 붙이지 않는다. 시각은 넣지 않는다 (키트가 붙인다)";

    static final String[] ALERT_KEYS = {"등급", "제목", "상황", "무슨 일", "원인", "영향", "할 일", "수치", "위치", "확인 못 함"};

    /** 알림 블록의 `항목: 내용` 줄을 읽는다 (등급·제목이 없으면 빈 맵: 옛 형식) */
    public static Map<String, String> alertFields(String msg) {
        Map<String, String> f = new java.util.LinkedHashMap<String, String>();
        for (String line : msg.split("\n")) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*[-*•]?\\s*\\**([가-힣 ]+?)\\**\\s*[:：]\\s*(.+)$").matcher(line);
            if (m.find()) {
                String k = m.group(1).trim();
                for (String want : ALERT_KEYS) {
                    if (want.equals(k) && !f.containsKey(k)) {
                        f.put(k, m.group(2).trim());
                    }
                }
            }
        }
        if (!f.containsKey("상황") && f.containsKey("무슨 일")) {
            f.put("상황", f.get("무슨 일"));   // 옛 항목 이름
        }
        return f.containsKey("등급") && f.containsKey("제목") ? f : new java.util.LinkedHashMap<String, String>();
    }

    static String gradeEmoji(String grade) {
        return grade.contains("조치 필요") && !grade.contains("불필요") ? "🚨" : grade.contains("확인") ? "⚠️" : "ℹ️";
    }

    static boolean none(String v) {
        return v == null || v.isEmpty() || v.matches("^(없음|없어요|해당 없음)[.]?$");
    }

    /** AI가 붙인 알림 메시지 블록 (없으면 빈 문자열) */
    public static String alertMessage(String result) {
        int start = result.lastIndexOf(ALERT_FENCE);
        if (start < 0) {
            return "";
        }
        String body = result.substring(start + ALERT_FENCE.length());
        int end = body.indexOf("```");
        return (end >= 0 ? body.substring(0, end) : body).trim();
    }

    /** Slack 본문: 알림 메시지 블록이 있으면 그대로, 없으면 원인·3줄 요약 */
    public static String slackText(Alert a, String result) {
        return slackText(a, result, new SimpleDateFormat("HH:mm").format(new Date()), null);
    }

    /** file: 전체 분석 파일 이름 (없으면 폴더만 안내) */
    public static String slackText(Alert a, String result, String time, String file) {
        String more = "_자세히: 이 프로젝트의 Claude에게 \"방금 알림 자세히\" · 전체 분석 ~/.kit/alerts/" + (file == null ? "" : file) + "_";
        String msg = alertMessage(result);
        Map<String, String> f = alertFields(msg);
        if (!f.isEmpty()) {   // 항목 형식: 모양은 키트가 일정하게 그린다
            String g = f.get("등급");
            StringBuilder b = new StringBuilder();
            b.append(gradeEmoji(g)).append(" *").append(g.replaceAll("^[^가-힣]+", "")).append("* · ").append(f.get("제목"))
                    .append("  _").append(time).append(a.project != null ? " · " + a.project : "").append("_\n\n");
            for (String k : new String[]{"상황", "원인", "영향", "할 일"}) {
                if (f.containsKey(k)) {
                    b.append("• *").append(k).append("*  ").append(f.get(k)).append('\n');
                }
            }
            if (f.containsKey("수치")) {
                b.append("\n📊 ").append(f.get("수치"));
            }
            if (f.containsKey("위치")) {
                b.append("\n📍 ").append(f.get("위치"));
            }
            if (f.containsKey("확인 못 함") && !none(f.get("확인 못 함"))) {
                b.append("\n❔ 확인 못 함: ").append(f.get("확인 못 함"));
            }
            return b.toString().trim() + "\n\n" + more;
        }
        if (!msg.isEmpty()) {
            int nl = msg.indexOf('\n');
            String head = nl < 0 ? msg : msg.substring(0, nl);
            String rest = nl < 0 ? "" : msg.substring(nl);
            return "*" + head + "*" + rest + "\n\n" + more;
        }
        String cause = firstCause(result);
        return "🔎 *자동 분석: " + a.name + "*" + (cause.isEmpty() ? "" : "\n*가장 유력한 원인*: " + cause)
                + "\n" + summary(result) + "\n" + more;
    }

    /** 분석 하나를 돌리고 결과 파일 경로를 돌려준다 */
    public Path analyze(Alert a) throws IOException, InterruptedException {
        return analyze(a, o.project);
    }

    /** 프로젝트를 정해서 분석 (kit watch에 프로젝트가 여러 개일 때) */
    public Path analyze(Alert a, Path project) throws IOException, InterruptedException {
        Files.createDirectories(alertsDir());
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        Path outFile = alertsDir().resolve(stamp + "-" + a.name.replaceAll("[^\\w가-힣-]+", "_") + ".md");
        String p = prompt(a);
        String result;
        String meta = "";
        long started = System.currentTimeMillis();
        if (o.dryRun) {
            result = "(연습 실행: AI를 부르지 않았습니다. 실제로는 아래 요청을 보냅니다)\n\n" + p;
        } else {
            Path log = Files.createTempFile("kit-watch-", ".json");
            ProcessBuilder pb = new ProcessBuilder(command(p)).directory(project.toFile())
                    .redirectErrorStream(true).redirectOutput(log.toFile());
            pb.environment().putAll(projectEnv(project));   // 스킬 스크립트 접속 설정 (명령 앞에 붙이면 허용 목록에 안 맞음)
            pb.environment().put("PATH", withToolPaths(pb.environment().get("PATH"), env.home()));
            Process pr = pb.start();
            Thread kill = new Thread(pr::destroy);   // kit watch --stop 으로 꺼지면 진행 중인 분석(claude)도 같이 끈다
            Runtime.getRuntime().addShutdownHook(kill);
            boolean finished = pr.waitFor(o.timeoutMinutes, TimeUnit.MINUTES);
            try {
                Runtime.getRuntime().removeShutdownHook(kill);
            } catch (IllegalStateException shuttingDown) {
                // 이미 끄는 중
            }
            if (!finished) {
                pr.destroyForcibly();
                result = "분석 시간 초과 (" + o.timeoutMinutes + "분)";
            } else {
                String raw = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
                result = extract(raw);
                JsonNode n = lastJson(raw);
                if (n != null) {
                    meta = String.format(" · %d턴 · $%.3f(추정)", n.path("num_turns").asInt(), n.path("total_cost_usd").asDouble());
                }
            }
            Files.deleteIfExists(log);
        }
        long sec = (System.currentTimeMillis() - started) / 1000;
        String doc = "# 자동 분석: " + a.name + "\n\n> " + Instant.now() + " · " + sec + "초" + meta
                + " · 프로젝트 " + project + "\n\n## 받은 알림\n```\n" + a.text + "```\n\n" + result + "\n";
        Files.write(outFile, doc.getBytes(StandardCharsets.UTF_8));
        notifyAll(a, result, outFile);
        return outFile;
    }

    public static JsonNode lastJson(String raw) {
        try {
            JsonNode whole = JSON.readTree(raw.trim());   // --output-format json 은 보통 한 덩어리
            if (whole != null && whole.has("result")) {
                return whole;
            }
        } catch (IOException ignored) {
            // 줄 단위로 다시 찾는다
        }
        JsonNode found = null;
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.startsWith("{")) {
                try {
                    JsonNode n = JSON.readTree(line);
                    if (n.has("result")) {
                        found = n;
                    }
                } catch (IOException ignored) {
                    // 다른 출력은 건너뛴다
                }
            }
        }
        return found;
    }

    static String extract(String raw) {
        JsonNode n = lastJson(raw);
        if (n != null) {
            return n.path("result").asText();
        }
        return "분석 결과를 받지 못했습니다. claude 출력 끝부분:\n```\n" + raw.substring(Math.max(0, raw.length() - 1500)) + "\n```";
    }

    /** 원인 후보 1번 제목 (없으면 빈 문자열) */
    static String firstCause(String result) {
        for (String line : result.split("\n")) {
            if (line.startsWith("### 1.")) {
                return line.substring(6).replaceAll("\\s+—\\s+가능성.*$", "").trim();
            }
        }
        return "";
    }

    public static String summary(String result) {
        int k = result.indexOf("3줄 요약");   // 팀 스킬 답변 형식: "**3줄 요약**" 아래 번호 3줄
        if (k >= 0) {
            List<String> lines = new ArrayList<String>();
            for (String l : result.substring(k).split("\n")) {
                if (l.trim().matches("^\\d[.)].*")) {
                    lines.add(l.trim());
                    if (lines.size() == 3) {
                        break;
                    }
                }
            }
            if (!lines.isEmpty()) {
                String s = String.join("\n", lines);
                return s.length() > 600 ? s.substring(0, 600) + "…" : s;
            }
        }
        int i = result.indexOf("## 요약");
        String s = i >= 0 ? result.substring(i + 5) : result;
        int j = s.indexOf("\n## ");
        s = (j > 0 ? s.substring(0, j) : s).trim();
        return s.length() > 600 ? s.substring(0, 600) + "…" : s;
    }

    /**
     * 다음 Claude 대화 맨 앞에 알릴 한 줄 (푸시 리뷰와 같은 자리: ~/.kit/reviews/pending, UserPromptSubmit 훅 kit review --notes 가 한 번 출력).
     * 사람이 "방금 알림 자세히"라고 하면 AI가 이 줄의 파일을 열어 이어서 설명한다.
     */
    void nextChatNote(Alert a, Map<String, String> f, Path file) {
        if (o.dryRun) {
            return;
        }
        String home = env.home().toString();
        String shown = file.toString().startsWith(home) ? "~" + file.toString().substring(home.length()) : file.toString();
        String what = f.isEmpty() ? a.name : f.get("등급").replaceAll("^[^가-힣]+", "") + " · " + f.get("제목")
                + (none(f.get("할 일")) ? "" : " → 할 일: " + f.get("할 일"));
        try {
            Path p = env.kitDir().resolve("reviews").resolve("pending");
            Files.createDirectories(p.getParent());
            Files.write(p, ("[팀 AI 키트] 자동 분석(" + (a.project != null ? a.project : a.name) + "): " + what + " · 전체: " + shown + "\n")
                    .getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 대화 알림 실패는 분석·Slack에 영향 없음
        }
    }

    /** watch.py의 "[00:08:07] ℹ [테스트 DB stylehub_test] 행 락 대기 19건 (감시 대상 … 밖 …)" 줄 */
    static final java.util.regex.Pattern OTHER_DB = java.util.regex.Pattern.compile(
            "^\\[(\\d{2}:\\d{2}):\\d{2}] ℹ \\[((?:테스트|다른) DB [^\\]]+)] (.*?)(?: \\(감시 대상.*)?$");

    /** 감시 대상이 아닌 DB(테스트 DB 등)의 일은 AI 분석·Slack 없이 다음 대화에 한 줄만 남긴다. 아직 안 본 같은 DB 줄이 있으면 더 쌓지 않는다 */
    public void otherDbNote(String project, String line) {
        java.util.regex.Matcher m = OTHER_DB.matcher(line == null ? "" : line);
        if (o.dryRun || !m.matches()) {
            return;
        }
        try {
            Path p = env.kitDir().resolve("reviews").resolve("pending");
            String tag = "자동 감시(" + project + "): [" + m.group(2) + "]";
            if (Files.isRegularFile(p) && new String(Files.readAllBytes(p), StandardCharsets.UTF_8).contains(tag)) {
                return;
            }
            Files.createDirectories(p.getParent());
            Files.write(p, ("[팀 AI 키트] " + tag + " " + m.group(3) + " (" + m.group(1)
                    + ") · 감시 대상 DB 밖이라 분석하지 않았어요. 끄려면 프로젝트 AGENTS.md에 WATCH_TEST_DB=off\n")
                    .getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 대화 알림 실패는 감시에 영향 없음
        }
    }

    /** 감지 즉시 알림 (분석은 1~2분 걸리므로 먼저 알린다) */
    public void notifyDetected(Alert a, Path project) {
        desktop("kit 감지: " + a.name + " · " + project.getFileName(), "원인을 분석하고 있어요. 1~2분 뒤 결과를 알려 드려요");
    }

    private void desktop(String title, String msg) {
        if (!o.desktopNotify || !System.getProperty("os.name", "").toLowerCase().contains("mac")) {
            return;
        }
        String m = msg.replace("\"", "'").replace("\\", "/").replace("\n", " ");
        try {
            new ProcessBuilder("osascript", "-e", "display notification \"" + (m.length() > 180 ? m.substring(0, 180) + "…" : m)
                    + "\" with title \"" + title.replace("\"", "'") + "\"")
                    .redirectErrorStream(true).redirectOutput(new File("/dev/null")).start();
        } catch (IOException ignored) {
            // 알림 실패는 분석 결과에 영향 없음
        }
    }

    private void notifyAll(Alert a, String result, Path file) {
        String msg = alertMessage(result);
        Map<String, String> f = alertFields(msg);
        nextChatNote(a, f, file);
        if (!f.isEmpty()) {   // 맥 알림은 짧게: 제목 + 상황 → 할 일
            String todo = f.get("할 일");
            desktop("kit " + gradeEmoji(f.get("등급")) + " " + f.get("제목"),
                    (f.containsKey("상황") ? f.get("상황") : "") + (none(todo) ? "" : " → " + todo));
        } else {
            desktop("kit 자동 분석: " + a.name, msg.isEmpty() ? summary(result) : msg);
        }
        if (o.slackWebhookFile != null) {
            try {
                String url = new String(Files.readAllBytes(o.slackWebhookFile), StandardCharsets.UTF_8).trim();
                Map<String, String> body = new HashMap<String, String>();
                body.put("text", slackText(a, result, new SimpleDateFormat("HH:mm").format(new Date()), file.getFileName().toString()));
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = c.getOutputStream()) {
                    os.write(JSON.writeValueAsBytes(body));
                }
                int code = c.getResponseCode();
                System.out.println("Slack 전송: " + (code == 200 ? "성공" : "실패 (HTTP " + code + ")"));   // 감시 기록에 남김
            } catch (IOException e) {
                System.out.println("Slack 전송 실패: " + e.getClass().getSimpleName());   // 웹훅 주소는 출력하지 않는다
            }
        }
    }
}
