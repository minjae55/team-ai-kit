package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;

import kit.command.ShareCommand;
import kit.core.KitEnv;
import kit.core.TeamBranch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 태스크를 내 다른 PC와 맞춘다. 서버 없이 프로젝트 저장소의 kit-team 브랜치 tasks/<나>/<태스크 ID>.json 에 올리고 받는다.
 * - 켠 프로젝트(kit share on --what tasks, 화면의 🔄 동기화)만. 공개 저장소는 켤 수 없다
 * - 올리는 것: 제목·본문·도구·모델·상태·보관 여부와 최근 대화 몇 개. 로그·첨부·권한 규칙·PC 경로는 올리지 않는다
 * - 같은 태스크 ID끼리 맞추고, 나중에 바뀐 쪽(at)이 이긴다
 */
public final class TaskSync {

    public static final String KIND = "tasks";
    static final int TALK_MAX = 8;
    static final int TALK_CHARS = 1500;
    static final long FLUSH_MS = 15_000;
    static final long PULL_MS = 60_000;

    /** 팀 브랜치 읽고 쓰기. 시험에서는 메모리로 바꿔 끼운다 */
    interface Remote {
        boolean fetch(Path repo) throws IOException;

        List<String> list(Path repo, String prefix) throws IOException;

        String read(Path repo, String path) throws IOException;

        void put(Path repo, Map<String, String> files, String message) throws IOException;
    }

    /** 브랜치에 올라가는 태스크 한 건 */
    public static final class Rec {
        public int v = 1;
        public String id;
        public String task = "";
        public boolean titleAuto;
        public String goal = "";
        public String agent = "claude";
        public String model = "";
        /** 저장소 안의 폴더 (저장소 맨 위면 빈 값). PC마다 다른 절대 경로 대신 */
        public String sub = "";
        public String status = "idle";
        public boolean archived;
        public boolean deleted;
        public String device = "";
        public String deviceId = "";
        public long at;
        /** AI가 사람에게 물은 질문 (없으면 빈 값). null은 이 값을 모르는 옛 버전이 올린 것 */
        public String ask;
        /** 누르기만 하면 되는 예상 답 */
        public List<String> replies;
        /** 결과 확인(검토)을 기다리는지 */
        public Boolean review;
        /** 최근 대화 (오래된 것부터): {k: me|ai, t: 글} */
        public List<Map<String, String>> talk = new ArrayList<Map<String, String>>();
    }

    final Remote remote;
    final String deviceId;
    final String deviceName;
    private final Supplier<List<Path>> repos;
    private final Function<Path, String> owner;
    private final Function<String, Path> rootOf;
    private final Map<String, Object[]> pending = new ConcurrentHashMap<String, Object[]>();   // id -> {repo, Rec}
    private final Map<String, String> lastDigest = new ConcurrentHashMap<String, String>();
    private final Map<String, Path> roots = new ConcurrentHashMap<String, Path>();
    /** 마지막으로 받은 브랜치의 태스크마다 지문·시각 (내가 올린 것 포함). 화면을 다시 켠 뒤 무엇을 올릴지 정한다 */
    private final Map<String, String> remoteDigest = new ConcurrentHashMap<String, String>();
    private final Map<String, Long> remoteAt = new ConcurrentHashMap<String, Long>();
    private volatile List<Path> repoCache;
    private volatile long repoCacheAt;
    volatile String lastError;
    volatile long lastPull;
    private volatile boolean poke;

    TaskSync(Remote remote, String deviceId, String deviceName, Supplier<List<Path>> repos, Function<Path, String> owner, Function<String, Path> rootOf) {
        this.remote = remote;
        this.deviceId = deviceId;
        this.deviceName = deviceName;
        this.repos = repos;
        this.owner = owner;
        this.rootOf = rootOf;
    }

    static TaskSync forEnv(final KitEnv env) {
        String[] dev = device(env);
        return new TaskSync(teamRemote(), dev[0], dev[1], () -> enabledRepos(env), TaskSync::ownerKey, TaskSync::gitRoot);
    }

    // ---- 켜기·끄기 ----

    /** share.json 에서 tasks 를 켠 저장소들 (이 PC의 경로) */
    static List<Path> enabledRepos(KitEnv env) {
        List<Path> out = new ArrayList<Path>();
        Path f = env.kitDir().resolve("share.json");
        try {
            if (!Files.isRegularFile(f)) {
                return out;
            }
            JsonNode root = WorkspaceStore.JSON.readTree(f.toFile());
            java.util.Iterator<Map.Entry<String, JsonNode>> it = root.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                for (JsonNode k : e.getValue()) {
                    if (KIND.equals(k.asText()) && Files.isDirectory(Paths.get(e.getKey()))) {
                        out.add(Paths.get(e.getKey()));
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 못 읽으면 꺼진 것으로 본다
        }
        return out;
    }

    List<Path> repos() {
        long now = System.currentTimeMillis();
        if (repoCache == null || now - repoCacheAt > 10_000) {
            repoCache = repos.get();
            repoCacheAt = now;
        }
        return repoCache;
    }

    void forgetRepos() {
        repoCache = null;
    }

    /** 동기화를 막 켰을 때: 기억해 둔 지문을 잊어서 지금 있는 태스크를 모두 올리게 한다 */
    void resetDigests() {
        lastDigest.clear();
    }

    /** 이 폴더가 속한 저장소가 동기화를 켰으면 그 저장소 경로, 아니면 null */
    Path enabledRoot(String workingDirectory) {
        if (workingDirectory == null || workingDirectory.isEmpty()) {
            return null;
        }
        Path root = roots.get(workingDirectory);
        if (root == null) {
            root = rootOf.apply(workingDirectory);
            if (root == null) {
                return null;
            }
            roots.put(workingDirectory, root);
        }
        for (Path r : repos()) {
            if (same(r, root)) {
                return r;
            }
        }
        return null;
    }

    static boolean same(Path a, Path b) {
        return ShareCommand.real(a).equalsIgnoreCase(ShareCommand.real(b));
    }

    // ---- 올리기 ----

    /** 바뀐 것이 있으면 올릴 줄에 넣고 그 시각(at)을 돌려준다. 바뀐 게 없거나 꺼진 프로젝트면 null */
    Long offer(String workingDirectory, Rec r) {
        Path repo = enabledRoot(workingDirectory);
        if (repo == null) {
            return null;
        }
        r.sub = sub(repo, workingDirectory);
        String d = digest(r);
        if (d.equals(lastDigest.get(r.id))) {
            return null;
        }
        lastDigest.put(r.id, d);
        r.at = System.currentTimeMillis();
        r.device = deviceName;
        r.deviceId = deviceId;
        pending.put(r.id, new Object[]{repo, r});
        return r.at;
    }

    /** 받아 온 내용을 적용한 뒤 지금 상태를 기억해 둔다 (받은 것을 그대로 되돌려 올리지 않게) */
    void applied(String workingDirectory, Rec local) {
        Path repo = enabledRoot(workingDirectory);
        local.sub = repo == null ? "" : sub(repo, workingDirectory);
        lastDigest.put(local.id, digest(local));
        pending.remove(local.id);
    }

    static String sub(Path repo, String workingDirectory) {
        try {
            String s = Paths.get(ShareCommand.real(repo)).relativize(Paths.get(ShareCommand.real(Paths.get(workingDirectory)))).toString().replace('\\', '/');
            return s.startsWith("..") ? "" : s;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** 바뀐 것을 비교할 지문: 시각·PC는 빼고 내용만 */
    static String digest(Rec r) {
        try {
            Rec c = WorkspaceStore.JSON.readValue(WorkspaceStore.JSON.writeValueAsBytes(r), Rec.class);
            c.at = 0;
            c.device = "";
            c.deviceId = "";
            return sha(WorkspaceStore.JSON.writeValueAsString(c));
        } catch (IOException e) {
            return String.valueOf(System.nanoTime());
        }
    }

    /** 모아 둔 것을 저장소마다 한 커밋으로 올린다. 실패하면 다음에 다시 */
    void flush() {
        if (pending.isEmpty()) {
            return;
        }
        Map<Path, Map<String, String>> byRepo = new LinkedHashMap<Path, Map<String, String>>();
        Map<Path, List<String>> ids = new LinkedHashMap<Path, List<String>>();
        List<Object[]> taken = new ArrayList<Object[]>();
        for (String id : new ArrayList<String>(pending.keySet())) {
            Object[] p = pending.remove(id);
            if (p == null) {
                continue;
            }
            Path repo = (Path) p[0];
            Rec r = (Rec) p[1];
            String json;
            try {
                json = WorkspaceStore.JSON.writeValueAsString(r);
            } catch (IOException e) {
                continue;
            }
            String secret = secretIn(json);
            if (secret != null) {
                lastError = "「" + cut(r.task, 30) + "」에 비밀값으로 보이는 내용(" + secret + ")이 있어 올리지 않았어요. 지우고 다시 저장하면 올라가요";
                lastDigest.remove(id);
                continue;
            }
            byRepo.computeIfAbsent(repo, k -> new LinkedHashMap<String, String>()).put(path(repo, id), json + "\n");
            ids.computeIfAbsent(repo, k -> new ArrayList<String>()).add(id);
            taken.add(p);
        }
        for (Map.Entry<Path, Map<String, String>> e : byRepo.entrySet()) {
            try {
                remote.put(e.getKey(), e.getValue(), "kit: 태스크 " + e.getValue().size() + "개 (" + deviceName + ")");
                lastError = null;
            } catch (IOException | RuntimeException ex) {
                lastError = "태스크를 올리지 못했어요 (" + e.getKey().getFileName() + "): " + cut(String.valueOf(ex.getMessage()), 200);
                for (Object[] p : taken) {   // 나중에 바뀐 것이 없으면 다시 올린다
                    Rec r = (Rec) p[1];
                    if (e.getKey().equals(p[0]) && !pending.containsKey(r.id)) {
                        pending.put(r.id, p);
                    }
                }
            }
        }
    }

    String path(Path repo, String id) {
        return "tasks/" + owner.apply(repo) + "/" + id + ".json";
    }

    // ---- 받기 ----

    /** 켠 저장소마다 받아서 다른 PC가 올린 태스크를 넘긴다 (저장소, 태스크) */
    void pull(java.util.function.BiConsumer<Path, Rec> apply) {
        lastPull = System.currentTimeMillis();
        for (Path repo : repos()) {
            try {
                if (!remote.fetch(repo)) {
                    continue;   // 아직 아무도 안 올렸다
                }
                String prefix = "tasks/" + owner.apply(repo) + "/";
                for (String p : remote.list(repo, prefix)) {
                    if (!p.endsWith(".json")) {
                        continue;
                    }
                    String json = remote.read(repo, p);
                    if (json == null) {
                        continue;
                    }
                    Rec r;
                    try {
                        r = WorkspaceStore.JSON.readValue(json, Rec.class);
                    } catch (IOException bad) {
                        continue;   // 깨진 파일은 건너뛴다
                    }
                    if (r.id == null || !WorkspaceStore.validId(r.id)) {
                        continue;
                    }
                    remoteDigest.put(r.id, digest(r));
                    remoteAt.put(r.id, r.at);
                    if (deviceId.equals(r.deviceId)) {
                        continue;   // 내가 올린 것
                    }
                    apply.accept(repo, r);
                }
            } catch (IOException | RuntimeException e) {
                lastError = "다른 PC의 태스크를 받지 못했어요 (" + repo.getFileName() + "): " + cut(String.valueOf(e.getMessage()), 200);
            }
        }
    }

    /**
     * 받은 뒤 이 PC의 태스크와 비교: 브랜치와 같으면 기억만 하고, 브랜치에 없거나 여기가 더 나중이면 올려야 한다(true).
     * 화면을 다시 켰을 때 못 올린 것을 마저 올리고, 그대로인 것은 또 올리지 않는다
     */
    boolean reconcile(String workingDirectory, Rec local, long localAt) {
        Path repo = enabledRoot(workingDirectory);
        if (repo == null) {
            return false;
        }
        local.sub = sub(repo, workingDirectory);
        String d = digest(local);
        if (d.equals(remoteDigest.get(local.id))) {
            lastDigest.put(local.id, d);
            return false;
        }
        Long ra = remoteAt.get(local.id);
        if (ra == null || localAt > ra) {   // 같으면 방금 받은 것: 되돌려 올리지 않는다
            lastDigest.remove(local.id);
            return !pending.containsKey(local.id);
        }
        return false;
    }

    /** 화면이 열렸거나 켰을 때: 다음 주기를 기다리지 않고 받는다 */
    void pokeNow() {
        poke = true;
    }

    void start(final Runnable pullJob) {
        Thread t = new Thread(() -> {
            long lastFlush = 0;
            boolean first = true;
            while (true) {
                try {
                    Thread.sleep(first ? 3_000 : 1_000);
                    first = false;
                    long now = System.currentTimeMillis();
                    if (poke || now - lastPull > PULL_MS) {
                        poke = false;
                        pullJob.run();
                    }
                    if (now - lastFlush > FLUSH_MS) {
                        lastFlush = now;
                        flush();
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException ignored) {
                    // 다음 주기에 다시
                }
            }
        }, "kit-task-sync");
        t.setDaemon(true);
        t.start();
    }

    // ---- 비밀값·공개 저장소 ----

    private static final Pattern SECRET = Pattern.compile(
            "(gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{30,}|sk-[A-Za-z0-9_-]{20,}|AKIA[0-9A-Z]{16}|xox[abprs]-[A-Za-z0-9-]{10,}"
                    + "|-----BEGIN [A-Z ]*PRIVATE KEY-----|(?i:(?:password|passwd|secret|api[_-]?key|token)\\s*[:=]\\s*[\"']?[^\\s\"',}]{8,}))");

    /** 비밀값처럼 보이는 것의 종류 (없으면 null). 값 자체는 돌려주지 않는다 */
    static String secretIn(String text) {
        Matcher m = SECRET.matcher(text == null ? "" : text);
        if (!m.find()) {
            return null;
        }
        String g = m.group(1);
        if (g.startsWith("gh") || g.startsWith("github_pat_")) {
            return "GitHub 토큰";
        }
        if (g.startsWith("sk-")) {
            return "API 키";
        }
        if (g.startsWith("AKIA")) {
            return "AWS 키";
        }
        if (g.startsWith("xox")) {
            return "Slack 토큰";
        }
        if (g.startsWith("-----BEGIN")) {
            return "개인 키";
        }
        return "비밀번호·토큰 설정";
    }

    private static final Pattern GITHUB = Pattern.compile("github\\.com[:/]+([^/\\s]+)/([^/\\s]+?)(?:\\.git)?/?$");

    /** origin 저장소가 공개인지: public, private, unknown (GitHub가 아니거나 확인 못 함) */
    public static String visibility(Path repo) {
        String url = run(repo, 10, "git", "remote", "get-url", "origin");
        if (url == null || url.trim().isEmpty()) {
            return "none";
        }
        Matcher m = GITHUB.matcher(url.trim());
        if (!m.find()) {
            return "unknown";
        }
        String name = m.group(1) + "/" + m.group(2);
        String gh = run(repo, 15, "gh", "repo", "view", name, "--json", "visibility", "--jq", ".visibility");
        if (gh != null && !gh.trim().isEmpty()) {
            String v = gh.trim().toLowerCase();
            return v.contains("public") ? "public" : v.contains("private") || v.contains("internal") ? "private" : "unknown";
        }
        try {   // gh 가 없으면 로그인 없이 물어본다: 비공개 저장소는 404
            HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com/repos/" + name).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            int code = c.getResponseCode();
            if (code == 404) {
                return "private";
            }
            if (code == 200) {
                try (InputStream in = c.getInputStream()) {
                    return WorkspaceStore.JSON.readTree(in).path("private").asBoolean(false) ? "private" : "public";
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 확인 못 함
        }
        return "unknown";
    }

    // ---- 기기·사람 ----

    /** 이 PC의 {id, 이름} (~/.kit/device.json). 처음이면 만든다 */
    static String[] device(KitEnv env) {
        Path f = env.kitDir().resolve("device.json");
        try {
            if (Files.isRegularFile(f)) {
                JsonNode n = WorkspaceStore.JSON.readTree(f.toFile());
                if (!n.path("id").asText("").isEmpty()) {
                    return new String[]{n.path("id").asText(), n.path("name").asText("이 PC")};
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 새로 만든다
        }
        String id = "pc-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        String name = hostName();
        try {
            Map<String, String> m = new LinkedHashMap<String, String>();
            m.put("id", id);
            m.put("name", name);
            Files.createDirectories(f.getParent());
            Files.write(f, WorkspaceStore.JSON.writeValueAsBytes(m));
        } catch (IOException ignored) {
            // 못 쓰면 이번 실행에서만 쓴다
        }
        return new String[]{id, name};
    }

    static String hostName() {
        String n = System.getenv("COMPUTERNAME");
        if (n == null || n.trim().isEmpty()) {
            n = run(null, 5, "hostname");
        }
        n = n == null ? "" : n.trim().replaceAll("\\.local$", "");
        return n.isEmpty() ? "이 PC" : cut(n, 40);
    }

    /** 브랜치에서 내 폴더 이름: git 이메일의 해시 (이메일은 드러내지 않고 PC가 달라도 같게). 없으면 이름 */
    static String ownerKey(Path repo) {
        String email = run(repo, 10, "git", "config", "user.email");
        if (email != null && !email.trim().isEmpty()) {
            return sha(email.trim().toLowerCase()).substring(0, 12);
        }
        String name = run(repo, 10, "git", "config", "user.name");
        return TeamBranch.safe(name == null ? "" : name);
    }

    static Path gitRoot(String dir) {
        String top = run(Paths.get(dir), 10, "git", "rev-parse", "--show-toplevel");
        return top == null || top.trim().isEmpty() ? null : Paths.get(top.trim());
    }

    static Remote teamRemote() {
        return new Remote() {
            public boolean fetch(Path repo) throws IOException {
                return new TeamBranch(repo).fetch();
            }

            public List<String> list(Path repo, String prefix) throws IOException {
                return new TeamBranch(repo).list(prefix);
            }

            public String read(Path repo, String path) throws IOException {
                return new TeamBranch(repo).read(path);
            }

            public void put(Path repo, Map<String, String> files, String message) throws IOException {
                new TeamBranch(repo).put(files, message);
            }
        };
    }

    // ---- 도움 ----

    /** 명령을 돌려 표준 출력. 실패하면 null */
    static String run(Path dir, int seconds, String... cmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);   // 실패하면 null 이라 오류 글은 섞여도 된다
            if (dir != null) {
                pb.directory(dir.toFile());
            }
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            Process p = pb.start();
            p.getOutputStream().close();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    b.write(buf, 0, n);
                }
            }
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0 ? new String(b.toByteArray(), StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static String sha(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : h) {
                b.append(String.format("%02x", x));
            }
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String cut(String s, int max) {
        String t = s == null ? "" : s;
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }
}
