package kit.ui;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;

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
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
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
        return recent(projectsDir, days, null);
    }

    /** diskCache: 요약을 남겨 둘 파일 (~/.kit/cache/sessions.json). 키트를 다시 켜도 바뀐 기록만 읽는다. null 이면 메모리에만 */
    public static List<Session> recent(Path projectsDir, int days, Path diskCache) throws IOException {
        // 화면 서버가 켜질 때 미리 읽는 것과 첫 화면 요청이 겹쳐도 같은 파일을 두 번 읽지 않게 한 번에 하나만
        synchronized (SessionLog.class) {
            return recentLocked(projectsDir, days, diskCache);
        }
    }

    private static List<Session> recentLocked(Path projectsDir, int days, Path diskCache) throws IOException {
        List<Session> out = new ArrayList<Session>();
        if (!Files.isDirectory(projectsDir)) {
            return out;
        }
        if (diskCache != null) {
            loadDisk(diskCache);
        }
        int before = CHANGES.get();
        long since = System.currentTimeMillis() - days * 86400000L;
        Set<Path> seen = new HashSet<Path>();
        List<Path> inRange = new ArrayList<Path>();
        try (DirectoryStream<Path> projects = Files.newDirectoryStream(projectsDir)) {
            for (Path project : projects) {
                if (!Files.isDirectory(project) || project.getFileName().toString().contains("kit-eval-")) {
                    continue;  // 스킬 eval이 돌린 세션은 내 활동이 아니다
                }
                try (DirectoryStream<Path> files = Files.newDirectoryStream(project, "*.jsonl")) {
                    for (Path f : files) {
                        seen.add(f);   // 기간 밖의 기록도 지우지는 않는다: 더 긴 기간을 보는 명령(kit 사용 효과)이 다시 쓴다
                        if (Files.getLastModifiedTime(f).toMillis() >= since) {
                            inRange.add(f);
                        }
                    }
                }
            }
        }
        for (Session s : cachedAll(inRange)) {
            if (s.start != null && s.prompts > 0 && !byKit(s.firstPrompt)) {
                out.add(s);
            }
        }
        if (CACHE.keySet().removeIf(p -> p.startsWith(projectsDir) && !seen.contains(p))) {
            CHANGES.incrementAndGet();
        }
        if (diskCache != null && CHANGES.get() != before) {
            saveDisk(diskCache);
        }
        out.sort((a, b) -> b.start.compareTo(a.start));
        return out;
    }

    /** 요약 방식(parse)을 바꾸면 올린다: 예전 형식으로 남긴 요약은 버리고 다시 읽는다 */
    static final int DISK_VERSION = 1;
    private static final AtomicInteger CHANGES = new AtomicInteger();
    private static final Set<Path> LOADED = ConcurrentHashMap.newKeySet();
    private static final ObjectMapper DISK = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .registerModule(new SimpleModule().addAbstractTypeMapping(Set.class, LinkedHashSet.class));

    /** 테스트용: 키트를 새로 켠 것처럼 메모리 캐시만 비운다 */
    static void forgetMemory() {
        CACHE.clear();
        LOADED.clear();
    }

    private static void loadDisk(Path file) {
        if (!LOADED.add(file.toAbsolutePath().normalize()) || !Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonNode root = DISK.readTree(file.toFile());
            if (root.path("version").asInt() != DISK_VERSION) {
                return;
            }
            JsonNode files = root.path("files");
            for (java.util.Iterator<String> it = files.fieldNames(); it.hasNext(); ) {
                String p = it.next();
                JsonNode e = files.get(p);
                Session s = DISK.treeToValue(e.get("session"), Session.class);
                CACHE.putIfAbsent(java.nio.file.Paths.get(p), new Object[] {e.path("mtime").asLong(), e.path("size").asLong(), s});
            }
        } catch (IOException | RuntimeException broken) {
            // 망가진 캐시는 없는 것으로 보고 기록을 다시 읽는다
        }
    }

    private static synchronized void saveDisk(Path file) {
        try {
            com.fasterxml.jackson.databind.node.ObjectNode root = DISK.createObjectNode();
            root.put("version", DISK_VERSION);
            com.fasterxml.jackson.databind.node.ObjectNode files = root.putObject("files");
            for (Map.Entry<Path, Object[]> e : CACHE.entrySet()) {
                com.fasterxml.jackson.databind.node.ObjectNode n = files.putObject(e.getKey().toString());
                n.put("mtime", (Long) e.getValue()[0]);
                n.put("size", (Long) e.getValue()[1]);
                n.set("session", DISK.valueToTree(e.getValue()[2]));
            }
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), "sessions", ".tmp");   // 화면과 세션 시작 훅이 동시에 써도 섞이지 않게
            try {
                DISK.writeValue(tmp.toFile(), root);
                try {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException noAtomic) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException | RuntimeException ignored) {
            // 캐시를 못 남겨도 화면은 그대로 쓴다 (다음에 다시 읽을 뿐)
        }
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
        CHANGES.incrementAndGet();
        return s;
    }

    /** 처음 열 때는 기록 수백 개를 읽어야 해서, 캐시에 없는 파일은 여러 코어로 나눠 읽는다. 순서는 files 그대로 */
    static List<Session> cachedAll(List<Path> files) throws IOException {
        int threads = Math.min(8, Runtime.getRuntime().availableProcessors());
        if (files.size() < 4 || threads < 2) {
            List<Session> out = new ArrayList<Session>();
            for (Path f : files) {
                out.add(cached(f));
            }
            return out;
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "kit-session-log");
            t.setDaemon(true);
            return t;
        });
        try {
            // 가장 큰 파일이 마지막에 혼자 남지 않게 큰 것부터 맡긴다
            List<Path> bySize = new ArrayList<Path>(files);
            Map<Path, Long> sizes = new HashMap<Path, Long>();
            for (Path f : files) {
                sizes.put(f, Files.size(f));
            }
            bySize.sort((a, b) -> Long.compare(sizes.get(b), sizes.get(a)));
            Map<Path, Future<Session>> started = new HashMap<Path, Future<Session>>();
            for (Path f : bySize) {
                started.put(f, pool.submit(() -> cached(f)));
            }
            List<Future<Session>> jobs = new ArrayList<Future<Session>>();
            for (Path f : files) {
                jobs.add(started.get(f));
            }
            List<Session> out = new ArrayList<Session>();
            for (Future<Session> j : jobs) {
                out.add(j.get());
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("대화 기록 읽기가 중단됨", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException) {
                throw (IOException) e.getCause();
            }
            throw new IOException(e.getCause());
        } finally {
            pool.shutdownNow();
        }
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
