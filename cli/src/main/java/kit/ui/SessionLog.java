package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Claude Code 세션 기록(~/.claude/projects/*\/*.jsonl)을 읽어 화면용으로 요약한다.
 * 내 PC에서만 읽고, 명령은 원문 대신 사람이 읽는 설명만 쓴다.
 */
public final class SessionLog {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern TAGS = Pattern.compile(
            "<(pasted_content|system-reminder|command-[a-z-]+|local-command-[a-z-]+)[^>]*>.*?</\\1[^>]*>", Pattern.DOTALL);

    public static final class Session {
        public String id;
        public String project = "";
        public String projectPath = "";
        public String title = "";
        public String firstPrompt = "";
        public String start;
        public String end;
        public int prompts;
        /** 사람이 보낸 요청 (태그 제거, 최대 300자) — 반복 패턴 찾기용 */
        public List<String> promptTexts = new ArrayList<String>();
        /** AI가 도구를 쓴 횟수 — 작업이 몇 단계였는지 가늠 */
        public int toolUses;
        public Set<String> skills = new LinkedHashSet<String>();
        /** 스킬 → 처음 쓴 때까지 쌓인 요청 수 (그다음 요청이 그 스킬 결과에 대한 반응) */
        public Map<String, Integer> skillAt = new HashMap<String, Integer>();
        /** 실패한 명령 설명 → 실패 횟수 */
        public Map<String, Integer> failedCommands = new HashMap<String, Integer>();
    }

    private SessionLog() {}

    public static List<Session> recent(Path projectsDir, int days) throws IOException {
        List<Session> out = new ArrayList<Session>();
        if (!Files.isDirectory(projectsDir)) {
            return out;
        }
        long since = System.currentTimeMillis() - days * 86400000L;
        Set<Path> seen = new HashSet<Path>();
        try (DirectoryStream<Path> projects = Files.newDirectoryStream(projectsDir)) {
            for (Path project : projects) {
                if (!Files.isDirectory(project) || project.getFileName().toString().contains("kit-eval-")) {
                    continue;  // 스킬 eval이 돌린 세션은 내 활동이 아니다
                }
                try (DirectoryStream<Path> files = Files.newDirectoryStream(project, "*.jsonl")) {
                    for (Path f : files) {
                        if (Files.getLastModifiedTime(f).toMillis() < since) {
                            continue;
                        }
                        Session s = cached(f);
                        seen.add(f);
                        if (s.start != null && s.prompts > 0 && !byKit(s.firstPrompt)) {
                            out.add(s);
                        }
                    }
                }
            }
        }
        CACHE.keySet().removeIf(p -> p.startsWith(projectsDir) && !seen.contains(p));
        out.sort((a, b) -> b.start.compareTo(a.start));
        return out;
    }

    /** 화면 새로고침마다 수백 MB 기록을 다시 읽지 않게, 수정 시각·크기가 그대로인 파일은 지난번 요약을 쓴다 */
    private static final Map<Path, Object[]> CACHE = new ConcurrentHashMap<Path, Object[]>();

    static Session cached(Path f) throws IOException {
        long mtime = Files.getLastModifiedTime(f).toMillis();
        long size = Files.size(f);
        Object[] c = CACHE.get(f);
        // 대화가 이어지면 파일이 길어지므로 크기도 같이 본다
        if (c != null && (Long) c[0] == mtime && (Long) c[1] == size) {
            return (Session) c[2];
        }
        Session s = parse(f);
        CACHE.put(f, new Object[] {mtime, size, s});
        return s;
    }

    /** 키트가 뒤에서 띄운 AI 대화(푸시 자동 리뷰, 자동 감시 분석)는 사람의 활동이 아니다: 사용 통계·스킬 후보에서 뺀다 */
    static boolean byKit(String firstPrompt) {
        return firstPrompt.startsWith("이번 푸시의 커밋들을 리뷰해 줘")
                || (firstPrompt.startsWith("(현재 시각:") && firstPrompt.contains("아래 알림이 방금 왔다"));
    }

    static Session parse(Path file) throws IOException {
        Session s = new Session();
        String name = file.getFileName().toString();
        s.id = name.length() > 8 ? name.substring(0, 8) : name;
        Map<String, String> bashById = new HashMap<String, String>();
        Set<String> failedIds = new LinkedHashSet<String>();
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = r.readLine()) != null) {
                JsonNode e;
                try {
                    e = JSON.readTree(line);
                } catch (IOException ex) {
                    continue;
                }
                if (e == null || !e.isObject()) {
                    continue;
                }
                String ts = e.path("timestamp").asText(null);
                if (ts != null) {
                    if (s.start == null || ts.compareTo(s.start) < 0) s.start = ts;
                    if (s.end == null || ts.compareTo(s.end) > 0) s.end = ts;
                }
                if (s.project.isEmpty() && e.hasNonNull("cwd")) {
                    Path cwd = file.getFileSystem().getPath(e.get("cwd").asText());
                    s.project = cwd.getFileName() == null ? "" : cwd.getFileName().toString();
                    s.projectPath = cwd.toString();
                }
                String type = e.path("type").asText("");
                if ("custom-title".equals(type) && e.hasNonNull("customTitle")) {
                    s.title = e.get("customTitle").asText();
                }
                JsonNode content = e.path("message").path("content");
                if ("user".equals(type)) {
                    StringBuilder text = new StringBuilder();
                    if (content.isTextual()) {
                        text.append(content.asText());
                    } else if (content.isArray()) {
                        for (JsonNode b : content) {
                            if ("text".equals(b.path("type").asText())) {
                                text.append(b.path("text").asText()).append('\n');
                            } else if ("tool_result".equals(b.path("type").asText()) && b.path("is_error").asBoolean(false)) {
                                failedIds.add(b.path("tool_use_id").asText());
                            }
                        }
                    }
                    if (isRealPrompt(e, text.toString())) {
                        s.prompts++;
                        String full = strip(text.toString());
                        if (!full.isEmpty()) {
                            s.promptTexts.add(full.length() > 300 ? full.substring(0, 300) : full);
                        }
                        if (s.firstPrompt.isEmpty()) {
                            s.firstPrompt = clean(text.toString());
                        }
                    }
                } else if ("assistant".equals(type) && content.isArray()) {
                    for (JsonNode b : content) {
                        if (!"tool_use".equals(b.path("type").asText())) {
                            continue;
                        }
                        s.toolUses++;
                        String tool = b.path("name").asText();
                        if ("Skill".equals(tool)) {
                            String skill = b.path("input").path("skill").asText("");
                            int colon = skill.lastIndexOf(':');
                            String skillName = colon >= 0 ? skill.substring(colon + 1) : skill;
                            s.skills.add(skillName);
                            if (!s.skillAt.containsKey(skillName)) {
                                s.skillAt.put(skillName, s.promptTexts.size());
                            }
                        } else if ("Bash".equals(tool)) {
                            bashById.put(b.path("id").asText(), b.path("input").path("description").asText("(설명 없음)"));
                        }
                    }
                }
            }
        }
        for (String id : failedIds) {
            String desc = bashById.get(id);
            if (desc != null) {
                Integer n = s.failedCommands.get(desc);
                s.failedCommands.put(desc, n == null ? 1 : n + 1);
            }
        }
        return s;
    }

    private static boolean isRealPrompt(JsonNode e, String text) {
        if (e.path("isMeta").asBoolean(false) || e.path("isSidechain").asBoolean(false)) {
            return false;
        }
        String t = text.trim();
        return !t.isEmpty() && !t.startsWith("<task-notification") && !t.startsWith("[Request interrupted")
                && !t.startsWith("<system-reminder") && !t.startsWith("Base directory for this skill");
    }

    /** 붙여넣은 내용·시스템 태그를 빼고 공백을 정리한 요청 본문 */
    static String strip(String text) {
        return TAGS.matcher(text).replaceAll("").replaceAll("\\s+", " ").trim();
    }

    static String clean(String text) {
        boolean pasted = text.contains("<pasted_content");
        String t = TAGS.matcher(text).replaceAll("").replaceAll("\\s+", " ").trim();
        if (t.isEmpty() && pasted) {
            return "[붙여넣은 내용]";
        }
        if (t.length() > 80) {
            t = t.substring(0, 80) + "…";
        }
        return t;
    }
}
