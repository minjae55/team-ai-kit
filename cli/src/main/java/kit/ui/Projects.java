package kit.ui;

import kit.core.AlertWatch;
import kit.core.KitEnv;
import kit.core.Usage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 내 프로젝트: 최근 AI로 작업한 폴더(AI 대화 기록의 작업 폴더 + 스킬 사용 기록)를 모아,
 * 프로젝트마다 사용 현황과 AI 작업 지침(AGENTS.md·CLAUDE.md) 상태를 보여 준다. 설정 없이 자동으로 쌓인다.
 */
public final class Projects {

    private final KitEnv env;
    private final boolean skipTemp;

    public Projects(KitEnv env) {
        this(env, true);
    }

    /** skipTemp=false 는 테스트용 (임시 폴더 안에 만든 프로젝트도 보이게) */
    public Projects(KitEnv env, boolean skipTemp) {
        this.env = env;
        this.skipTemp = skipTemp;
    }

    /** 임시 폴더(/tmp, macOS /var/folders, Java 임시 폴더) 안의 작업은 프로젝트로 보지 않는다 */
    private static boolean isTemp(String path) {
        String p = path.replace('\\', '/');
        String tmp = System.getProperty("java.io.tmpdir", "").replace('\\', '/').replaceAll("/+$", "");
        return p.startsWith("/tmp/") || p.startsWith("/private/tmp/") || p.startsWith("/var/folders/")
                || p.startsWith("/private/var/folders/") || p.toLowerCase().contains("/appdata/local/temp/")
                || (!tmp.isEmpty() && (p.startsWith(tmp + "/") || p.startsWith("/private" + tmp + "/")));
    }

    /** 에이전트가 만든 브랜치별 작업 폴더(.claude/worktrees/<이름>, .codex/worktrees/<이름>)는 원래 저장소로 묶는다 */
    static String mainRepo(String path) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(.+?)[\\\\/]\\.(?:claude|codex)[\\\\/]worktrees[\\\\/][^\\\\/]+(?:[\\\\/].*)?$").matcher(path);
        return m.matches() ? m.group(1) : path;
    }

    /** 앱이 대화마다 만드는 임시 작업 폴더 (Claude 데스크톱의 scratch-workspaces) */
    static boolean isAppScratch(String path) {
        String p = path.replace('\\', '/');
        return p.contains("/scratch-workspaces/") || p.contains("/Application Support/Claude/");
    }

    public List<Map<String, Object>> list(List<SessionLog.Session> sessions, int days) throws IOException {
        Map<String, Map<String, Object>> byPath = new LinkedHashMap<String, Map<String, Object>>();
        String since = Instant.now().minus(Duration.ofDays(days)).toString();
        for (SessionLog.Session s : sessions) {
            if (s.projectPath == null || s.projectPath.isEmpty()) {
                continue;
            }
            Map<String, Object> p = entry(byPath, mainRepo(s.projectPath));
            if (p == null) {
                continue;
            }
            if (s.end != null && s.end.compareTo(since) >= 0) {
                p.put("sessions", (Integer) p.get("sessions") + 1);
            }
            later(p, s.end);
        }
        for (Map.Entry<String, Usage.ProjectUse> e : new Usage(env).byProject(days).entrySet()) {
            Map<String, Object> p = entry(byPath, mainRepo(e.getKey()));
            if (p == null) {
                continue;
            }
            p.put("skillUses", (Integer) p.get("skillUses") + e.getValue().count);   // 워크트리 여러 개가 한 저장소로 묶이면 더한다
            @SuppressWarnings("unchecked")
            Map<String, Integer> skills = (Map<String, Integer>) p.get("skills");
            for (Map.Entry<String, Integer> k : e.getValue().skills.entrySet()) {
                skills.merge(k.getKey(), k.getValue(), Integer::sum);
            }
            later(p, e.getValue().lastUsed);
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(byPath.values());
        out.sort((a, b) -> String.valueOf(b.get("lastUsed")).compareTo(String.valueOf(a.get("lastUsed"))));
        if (out.size() > 12) {
            out = new ArrayList<Map<String, Object>>(out.subList(0, 12));
        }
        for (String path : linked()) {   // 직접 연결한 폴더는 기록이 없어도 뒤에 붙인다
            if (!byPath.containsKey(path) || !out.contains(byPath.get(path))) {
                byPath.remove(path);
                Map<String, Object> p = entry(byPath, path);
                if (p != null) {
                    out.add(p);
                }
            }
        }
        for (Map<String, Object> p : out) {
            inspect(p);
        }
        return out;
    }

    /** 프로젝트 하나를 만들거나 찾는다. 평가용 임시 폴더, 지금 없는 폴더, 홈 폴더 자체는 뺀다 */
    private Map<String, Object> entry(Map<String, Map<String, Object>> byPath, String path) {
        if (byPath.containsKey(path)) {
            return byPath.get(path);
        }
        if (path.contains("kit-eval-") || path.contains("kit-grader-test") || isAppScratch(path) || (skipTemp && isTemp(path))) {
            return null;
        }
        Path dir = Paths.get(path);
        if (!Files.isDirectory(dir) || dir.equals(env.home())) {
            return null;
        }
        Map<String, Object> p = new LinkedHashMap<String, Object>();
        p.put("name", dir.getFileName() == null ? path : dir.getFileName().toString());
        p.put("path", path);
        p.put("sessions", 0);
        p.put("skillUses", 0);
        p.put("skills", new LinkedHashMap<String, Integer>());
        p.put("lastUsed", "");
        byPath.put(path, p);
        return p;
    }

    private List<String> linked() {
        List<String> out = new ArrayList<String>();
        Path f = env.kitDir().resolve("ui-state.json");
        if (!Files.isRegularFile(f)) {
            return out;
        }
        try {
            for (com.fasterxml.jackson.databind.JsonNode n : new com.fasterxml.jackson.databind.ObjectMapper().readTree(f.toFile()).path("linkedProjects")) {
                out.add(n.asText(""));
            }
        } catch (IOException ignored) {
            // 화면 상태 파일이 깨졌으면 연결 목록 없이 보여 준다
        }
        return out;
    }

    private static void later(Map<String, Object> p, String time) {
        if (time != null && time.compareTo(String.valueOf(p.get("lastUsed"))) > 0) {
            p.put("lastUsed", time);
        }
    }

    /** AI 작업 지침 상태: 파일 유무, DB 종류, 지표 주소. 고칠 점은 problems에 사람이 읽는 말로 */
    static void inspect(Map<String, Object> p) {
        Path dir = Paths.get((String) p.get("path"));
        boolean agents = Files.isRegularFile(dir.resolve("AGENTS.md"));
        boolean claude = Files.isRegularFile(dir.resolve("CLAUDE.md"));
        p.put("agentsMd", agents);
        p.put("claudeMd", claude);
        List<String> problems = new ArrayList<String>();
        Map<String, String> vars = new LinkedHashMap<String, String>();
        try {
            vars.putAll(AlertWatch.projectEnv(dir));
        } catch (IOException ignored) {
            // 읽지 못하면 비어 있는 것으로 본다
        }
        if (!agents && !claude) {
            problems.add("AI 작업 지침이 없어요 → 그 폴더에서 AI에게 \"kit init 해줘\" (구성·명령·규칙 초안을 만들어요)");
        } else if (agents && !claude) {
            problems.add("Claude Code는 AGENTS.md를 직접 읽지 않아요 → CLAUDE.md에 @AGENTS.md 한 줄을 넣어요");
        }
        String type = vars.get("INCIDENT_DB_TYPE");
        boolean dbConfigured = vars.containsKey("INCIDENT_DB_CNF") || vars.containsKey("INCIDENT_DB_CONTAINER");
        p.put("dbType", type != null ? type : dbConfigured ? "mysql(기본값)" : null);
        if (dbConfigured && type == null) {
            p.put("dbHint", "DB 종류가 적혀 있지 않아 MySQL로 동작해요. PostgreSQL이면 AGENTS.md에 INCIDENT_DB_TYPE=postgres");
        }
        p.put("prometheus", vars.get("PROM_URL"));
        p.put("problems", problems);
    }
}
