package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kit.adapter.ToolAdapter;
import kit.core.ChangeSummary;
import kit.core.Git;
import kit.core.Installer;
import kit.core.KitEnv;
import kit.core.LockFile;
import kit.core.ManagedBlock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** kit ui 화면에 보여 줄 데이터를 모은다. 모두 내 PC에 있는 파일에서 읽는다 (AI 토큰 사용 없음). */
public final class UiData {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final KitEnv env;

    public UiData(KitEnv env) {
        this.env = env;
    }

    public Map<String, Object> state() throws IOException {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        LockFile lock = LockFile.readOrNull(env.lockFile());
        boolean repo = Git.isRepo(env.repoDir());
        Profile profile = Profile.read(env);
        m.put("user", profile != null ? profile.name : userName());
        m.put("photo", profile != null ? profile.photo : "");
        m.put("icon", profile != null ? profile.icon : "");
        m.put("profileSet", profile != null);
        m.put("uiPrefs", UiPrefs.read(env));
        m.put("agentPerms", AgentPerms.read(env.kitDir()));
        m.put("taskCount", new WorkspaceStore(env.kitDir().resolve("workspace")).ids().size());   // 첫 화면 판단: 태스크가 있으면 이미 쓰던 사람
        m.put("agentNames", AgentNames.read(env));   // 처음 화면에 들어오면 이름·사진을 정하게 한다
        m.put("installed", lock != null);
        m.put("version", lock == null ? null : lock.version);
        String running = UiData.class.getPackage().getImplementationVersion();
        m.put("uiVersion", running == null ? null : "v" + running);   // 지금 떠 있는 화면 서버의 버전 (설치 버전과 다르면 다시 켜야 새 화면)
        m.put("pinned", lock == null ? null : lock.pinned);
        m.put("previous", lock == null ? null : lock.previous);
        m.put("lastCheck", lock == null ? null : lock.lastCheck);
        m.put("auto", new kit.core.ClaudeHooks(env).enabled() || new kit.core.AutoSync(env).enabled());
        String origin = repo ? Git.originUrl(env.repoDir()) : null;
        m.put("repoUrl", origin);                    // 어느 팀·회사의 키트를 받아 오는지
        m.put("repoWeb", Git.githubWebUrl(origin));  // GitHub면 웹 주소 (팀에 공유·이슈 링크용)
        m.put("team", repo ? team(profile) : null);
        List<Map<String, Object>> teamList = teams(profile);
        m.put("teams", teamList);
        m.put("projectRepos", teamList.isEmpty() ? new LinkedHashMap<String, String>() : projectRepos());   // 팀에 연결돼 있을 때만: 프로젝트 폴더 → GitHub owner/name (팀·개인 묶기)   // 연결한 팀 모두 (한 사람이 여러 팀에 속할 수 있다)   // 팀 정보(kit/team.json). null 이면 개인으로 쓰는 키트
        if (repo) {
            fetchInBackground(env.repoDir());   // GitHub의 새 버전을 확인 (화면을 막지 않게 뒤에서, 5분에 한 번)
        }
        m.put("checking", fetching);
        String latest = repo ? Git.latestTag(env.repoDir()) : null;
        m.put("latest", latest);
        boolean update = lock != null && latest != null && !latest.equals(lock.version);
        m.put("updateAvailable", update);
        if (update) {
            m.put("updatePreview", ChangeSummary.lines(env.repoDir(), lock.commit, latest,
                    allSkills(lock), ChangeSummary.skillsAt(env.repoDir(), latest), lock.disabled));
        }
        m.put("tools", tools(lock));
        m.put("agentsCli", new AgentLauncher(env).available());   // 빠른 실행에서 열 수 있는 터미널 AI 도구
        m.put("codexModels", AgentNames.codexModels(env));   // 모델 고르기: Codex CLI가 받아 둔 목록
        m.put("toolModels", AgentNames.toolDefaults(env));   // 모델을 안 고르면 각 도구가 쓰는 모델 (화면에 이름으로 보여 준다)
        m.put("health", health(lock, repo));
        m.put("skills", repo ? skills(lock) : Collections.emptyList());
        m.put("personalSkills", personalSkills(lock));
        m.put("news", repo ? news() : Collections.emptyList());
        List<SessionLog.Session> sessions = sessions();
        m.put("activity", activity(sessions));
        m.put("notes", notes(sessions));
        m.put("projectIcons", ProjectIcons.read(env));
        m.put("recommendations", new Recommender(env).recommend(sessions, dismissed()));
        List<Map<String, Object>> projects = new Projects(env).list(sessions, 30);
        m.put("projects", projects);
        List<Map<String, Object>> watch = SlowWatch.list(env, projects);
        m.put("metrics", new Metrics(env).read(withWatchDirs(projects, watch), uiState().path("metricsProject").asText(null)));
        m.put("alerts", alerts(20));
        m.put("slowWatch", watch);
        return m;
    }

    private static String userName() {
        try {
            Git.Result r = Git.run(null, "config", "--global", "user.name");
            if (r.ok() && !r.out.trim().isEmpty()) {
                return r.out.trim();
            }
        } catch (IOException ignored) {
            // git이 없으면 시스템 사용자 이름
        }
        return System.getProperty("user.name", "");
    }

    /** 스킬 설명 속 따옴표 문구를 "이렇게 말하면 돼요" 예시로 쓴다 */
    static List<String> examples(String description) {
        List<String> out = new ArrayList<String>();
        java.util.regex.Matcher mt = java.util.regex.Pattern.compile("[\"“]([^\"”]{2,40})[\"”]").matcher(description);
        while (mt.find() && out.size() < 4) {
            out.add(mt.group(1));
        }
        return out;
    }

    public List<SessionLog.Session> sessions() throws IOException {
        List<SessionLog.Session> out = new ArrayList<SessionLog.Session>();
        for (SessionLog.Session s : SessionLog.recent(env.home().resolve(".claude").resolve("projects"), 14, env.sessionCache())) {
            // kit watch 가 사람 없이 돌린 분석은 "자동 분석" 칸에 따로 보이므로 활동·추천에서 뺀다
            if (s.firstPrompt != null && s.firstPrompt.contains("아래 알림이 방금 왔다")) {
                continue;
            }
            out.add(s);
        }
        return out;
    }

    /** [나중에]로 숨긴 후보 (~/.kit/ui-state.json) */
    public Set<String> dismissed() throws IOException {
        Set<String> out = new TreeSet<String>();
        for (JsonNode n : uiState().path("dismissed")) {
            out.add(n.asText());
        }
        return out;
    }

    public void dismiss(String id) throws IOException {
        Set<String> d = dismissed();
        d.add(id);
        com.fasterxml.jackson.databind.node.ObjectNode state = uiState();
        state.set("dismissed", JSON.valueToTree(d));
        writeUiState(state);
    }

    /** 홈의 시스템 현황에서 볼 프로젝트 (폴더 경로, 빈 문자열이면 예전 설정) */
    public void selectMetricsProject(String path) throws IOException {
        com.fasterxml.jackson.databind.node.ObjectNode state = uiState();
        state.put("metricsProject", path == null ? "" : path);
        writeUiState(state);
    }

    /** 온보딩·설정에서 연결한 개발 프로젝트 폴더. 아직 AI를 쓴 기록이 없어도 프로젝트 목록에 보인다 */
    public void linkProject(String path) throws IOException {
        com.fasterxml.jackson.databind.node.ObjectNode state = uiState();
        com.fasterxml.jackson.databind.node.ArrayNode arr = state.has("linkedProjects") && state.get("linkedProjects").isArray()
                ? (com.fasterxml.jackson.databind.node.ArrayNode) state.get("linkedProjects") : state.putArray("linkedProjects");
        for (JsonNode n : arr) {
            if (n.asText("").equalsIgnoreCase(path)) {
                return;
            }
        }
        arr.add(path);
        writeUiState(state);
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Object[]> REPO_CACHE = new java.util.concurrent.ConcurrentHashMap<String, Object[]>();

    /** 넣은 프로젝트·태스크 폴더마다 origin 의 owner/name. git 을 부르므로 폴더마다 10분 동안 기억한다 */
    private Map<String, String> projectRepos() throws IOException {
        java.util.LinkedHashSet<String> dirs = new java.util.LinkedHashSet<String>(linkedProjects());
        WorkspaceStore store = new WorkspaceStore(env.kitDir().resolve("workspace"));
        for (String id : store.ids()) {
            try {
                dirs.add(store.loadConfig(id).workingDirectory);
            } catch (IOException ignored) {
                // 깨진 태스크는 건너뛴다
            }
        }
        String pinned = UiPrefs.read(env).get("tkProjs");
        if (pinned != null) {
            try {
                for (JsonNode n : JSON.readTree(pinned)) {
                    dirs.add(n.asText(""));
                }
            } catch (IOException ignored) {
                // 잘못된 값은 무시
            }
        }
        Map<String, String> out = new LinkedHashMap<String, String>();
        long now = System.currentTimeMillis();
        for (String d : dirs) {
            if (d == null || d.isEmpty() || !Files.isDirectory(java.nio.file.Paths.get(d))) {
                continue;
            }
            Object[] c = REPO_CACHE.get(d);
            if (c == null || now - (Long) c[1] > 600_000L) {
                Path root = TaskSync.gitRoot(d);
                String full = root == null ? null : TeamSetup.fullName(Git.originUrl(root));
                c = new Object[]{full == null ? "" : full, now};
                REPO_CACHE.put(d, c);
            }
            if (!((String) c[0]).isEmpty()) {
                out.put(d, (String) c[0]);
            }
        }
        return out;
    }

    public List<String> linkedProjects() throws IOException {
        List<String> out = new ArrayList<String>();
        for (JsonNode n : uiState().path("linkedProjects")) {
            out.add(n.asText(""));
        }
        return out;
    }

    /** 화면 상태 (~/.kit/ui-state.json): 숨긴 후보, 고른 프로젝트 등 */
    private com.fasterxml.jackson.databind.node.ObjectNode uiState() throws IOException {
        Path f = env.kitDir().resolve("ui-state.json");
        if (Files.exists(f)) {
            JsonNode n = JSON.readTree(f.toFile());
            if (n != null && n.isObject()) {
                return (com.fasterxml.jackson.databind.node.ObjectNode) n;
            }
        }
        return JSON.createObjectNode();
    }

    private void writeUiState(com.fasterxml.jackson.databind.node.ObjectNode state) throws IOException {
        Files.createDirectories(env.kitDir());
        JSON.writerWithDefaultPrettyPrinter().writeValue(env.kitDir().resolve("ui-state.json").toFile(), state);
    }

    private static Set<String> allSkills(LockFile lock) {
        Set<String> s = new TreeSet<String>();
        for (LockFile.ToolState st : lock.tools.values()) {
            s.addAll(st.skills);
        }
        return s;
    }

    private List<Map<String, Object>> tools(LockFile lock) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (ToolAdapter a : ToolAdapter.all()) {
            Map<String, Object> t = new LinkedHashMap<String, Object>();
            t.put("id", a.id());
            t.put("name", a.displayName());
            t.put("detected", a.detect(env));
            boolean installed = lock != null && lock.tools.containsKey(a.id());
            t.put("installed", installed);
            t.put("skillsDir", env.display(a.skillsDir(env)));
            t.put("contextFile", env.display(a.contextFile(env)));
            if (installed) {
                LockFile.ToolState st = lock.tools.get(a.id());
                t.put("skills", st.skills.size());
                try {
                    t.put("rules", st.contextFile != null && ManagedBlock.has(env.home().getFileSystem().getPath(st.contextFile)));
                } catch (IOException e) {
                    t.put("rules", false);
                }
            }
            boolean auto;
            try {
                // 예약 작업은 모든 도구에, Claude 훅은 Claude Code에만
                auto = new kit.core.AutoSync(env).enabled() || ("claude".equals(a.id()) && new kit.core.ClaudeHooks(env).enabled());
            } catch (IOException e) {
                auto = false;
            }
            t.put("autoUpdate", auto);
            out.add(t);
        }
        return out;
    }

    /** doctor와 같은 점검을 화면용으로 (아무것도 바꾸지 않음) */
    private List<Map<String, Object>> health(LockFile lock, boolean repo) throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (!repo) {
            out.add(item("error", "키트 레포가 없습니다"));
        }
        if (lock == null) {
            out.add(item("warn", "아직 설치하지 않았습니다"));
            return out;
        }
        for (Map.Entry<String, LockFile.ToolState> e : lock.tools.entrySet()) {
            ToolAdapter a = ToolAdapter.byId(e.getKey());
            if (a == null) {
                continue;
            }
            int broken = 0;
            for (String skill : e.getValue().skills) {
                Path p = a.skillsDir(env).resolve(skill);
                if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS) || (Files.isSymbolicLink(p) && !Files.exists(p))) {
                    broken++;
                }
            }
            out.add(broken == 0 ? item("ok", a.displayName() + ": 스킬 " + e.getValue().skills.size() + "개 정상")
                    : item("error", a.displayName() + ": 스킬 " + broken + "개가 없거나 깨짐"));
            Path cf = env.home().getFileSystem().getPath(e.getValue().contextFile);
            out.add(ManagedBlock.has(cf) ? item("ok", a.displayName() + ": 팀 원칙 연결됨")
                    : item("error", a.displayName() + ": 팀 원칙 연결이 없음"));
        }
        for (ToolAdapter a : ToolAdapter.all()) {
            if (!lock.tools.containsKey(a.id())) {
                out.add(item(a.detect(env) ? "warn" : "info", a.displayName() + (a.detect(env) ? ": 있지만 키트 미설치" : ": 이 PC에 없음"))
                );
                out.get(out.size() - 1).put("installTool", a.detect(env) ? a.id() : null);
            }
        }
        return out;
    }

    private static Map<String, Object> item(String level, String text) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("level", level);
        m.put("text", text);
        return m;
    }

    List<Map<String, Object>> skills(LockFile lock) throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Installer inst = new Installer(env, null, true);
        Map<String, int[]> rated = new Ratings(env).bySkill();
        kit.core.Usage.Summary usage = new kit.core.Usage(env).summary(30);
        boolean tracking = new kit.core.ClaudeHooks(env).enabled() || usage.firstRecord != null;
        for (String name : inst.repoSkills()) {
            Map<String, Object> s = new LinkedHashMap<String, Object>();
            s.put("name", name);
            s.put("source", env.skillSource(name).startsWith(env.skillsSource()) ? "kit" : "team");   // 기본 · 팀 공통
            String full = fullDescription(env.skillSource(name).resolve("SKILL.md"));
            s.put("description", description(env.skillSource(name).resolve("SKILL.md")));
            s.put("examples", examples(full));
            String body = body(env.skillSource(name).resolve("SKILL.md"));
            s.put("summary", summary(body, full));
            s.put("displayName", displayName(body, name));
            String tag = field(body, "> 핵심:");
            String sm = String.valueOf(s.get("summary"));
            s.put("tagline", tag != null ? tag : sm.length() > 22 ? sm.substring(0, 22) + "…" : sm);
            s.put("body", body);
            int[] mine = rated.get(name);
            s.put("myUp", mine == null ? 0 : mine[0]);
            s.put("myDown", mine == null ? 0 : mine[1]);
            kit.core.Usage.Stat st = usage.bySkill.get(name);
            int count = st == null ? 0 : st.count;
            s.put("used30", count);
            s.put("share30", usage.total == 0 ? 0 : Math.round(count * 1000.0 / usage.total) / 10.0);
            s.put("lastUsed", st == null || st.lastUsed == null ? null : st.lastUsed.toString());
            // 정리 후보: 기록을 30일 넘게 했는데 그동안 한 번도 안 쓴 스킬. 기록이 짧으면 판단하지 않는다
            s.put("usage", !tracking ? "off" : count > 0 ? "used" : usage.coversDays(30) ? "unused" : "short");
            s.put("enabled", lock == null || !lock.disabled.contains(name));
            kit.core.Verified v = kit.core.Verified.read(env.repoDir(), name);
            if (v != null) {
                s.put("verifiedPassed", v.passed);
                s.put("verifiedTotal", v.total);
                s.put("verifiedDate", v.date);
            }
            Path results = env.repoDir().resolve("evals").resolve(name).resolve("results.json");
            if (v == null && Files.exists(results)) {
                JsonNode root = JSON.readTree(results.toFile());
                Set<String> cases = new TreeSet<String>();
                String date = null;
                for (JsonNode r : root.path("runs")) {
                    cases.add(r.path("case").asText());
                    String d = r.path("date").asText(null);
                    if (d != null && (date == null || d.compareTo(date) > 0)) {
                        date = d;
                    }
                }
                s.put("verifiedCases", cases.size());
                s.put("verifiedDate", date);
            }
            out.add(s);
        }
        return out;
    }

    /** 키트가 깔지 않은 내 스킬 (AI 도구 스킬 폴더에 사람이 직접 둔 것). 보여 주기만 하고 키트는 건드리지 않는다 */
    List<Map<String, Object>> personalSkills(LockFile lock) {
        Map<String, Map<String, Object>> byName = new java.util.TreeMap<String, Map<String, Object>>();
        for (kit.adapter.ToolAdapter t : kit.adapter.ToolAdapter.all()) {
            Path dir = t.skillsDir(env);
            if (dir == null || !Files.isDirectory(dir)) {
                continue;
            }
            Set<String> managed = new java.util.HashSet<String>(lock == null ? Collections.<String>emptyList() : lock.tool(t.id()).skills);
            try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path p : ds) {
                    String name = p.getFileName().toString();
                    if (managed.contains(name) || !Files.isRegularFile(p.resolve("SKILL.md"))) {
                        continue;
                    }
                    Map<String, Object> s = byName.get(name);
                    if (s == null) {
                        s = new LinkedHashMap<String, Object>();
                        s.put("name", name);
                        s.put("description", description(p.resolve("SKILL.md")));
                        s.put("tools", new ArrayList<String>());
                        byName.put(name, s);
                    }
                    @SuppressWarnings("unchecked")
                    List<String> tools = (List<String>) s.get("tools");
                    tools.add(t.displayName());
                }
            } catch (IOException ignored) {
                // 읽지 못하는 폴더는 건너뛴다
            }
        }
        return new ArrayList<Map<String, Object>>(byName.values());
    }

    /** SKILL.md 본문 (frontmatter 제외) */
    static String body(Path skillMd) throws IOException {
        if (!Files.exists(skillMd)) {
            return "";
        }
        String text = new String(Files.readAllBytes(skillMd), StandardCharsets.UTF_8);
        if (text.startsWith("---")) {
            int end = text.indexOf("\n---", 3);
            if (end > 0) {
                text = text.substring(text.indexOf('\n', end + 1) + 1);
            }
        }
        return text.trim();
    }

    /** 본문에서 "> 키:" 로 시작하는 줄의 값 (없으면 null) */
    static String field(String body, String key) {
        for (String line : body.split("\\R")) {
            String t = line.trim();
            if (t.startsWith(key)) {
                return t.substring(key.length()).trim();
            }
        }
        return null;
    }

    /** 스킬 id → 한글 이름 (못 읽으면 id 그대로). 화면 밖(kit recap)에서도 쓴다 */
    public static String skillName(KitEnv env, String id) {
        try {
            Path md = env.skillSource(id).resolve("SKILL.md");
            if (Files.exists(md)) {
                return displayName(body(md), id);
            }
        } catch (IOException | RuntimeException ignored) {
            // 이름을 못 읽으면 id 그대로
        }
        return id;
    }

    /** 화면에 보일 한글 이름: 본문의 "> 이름:" 줄, 없으면 스킬 id */
    static String displayName(String body, String fallback) {
        for (String line : body.split("\\R")) {
            String t = line.trim();
            if (t.startsWith("> 이름:")) {
                return t.substring("> 이름:".length()).trim();
            }
        }
        return fallback;
    }

    /** 활동 제목 요약: 시각 메모·붙여 넣은 내용·이미지 표시·주소를 빼고 첫 문장만, 최대 max자 */
    public static String summarizePrompt(String prompt, int max) {
        if (prompt == null) {
            return "";
        }
        String t = prompt
                .replaceAll("(?s)<pasted_content[^>]*>.*?</pasted_content[^>]*>", " (붙여 넣은 내용) ")
                .replaceAll("\\(현재 시각:[^)]*\\)", " ")
                .replaceAll("\\[Image[^\\]]*\\]", " ")
                .replaceAll("https?://\\S+", " ")
                .replaceAll("\\s+", " ").trim();
        int cut = -1;
        for (String sep : new String[]{". ", "? ", "! ", "\n"}) {
            int i = t.indexOf(sep);
            if (i > 8 && (cut < 0 || i < cut)) {
                cut = i + 1;
            }
        }
        if (cut > 0) {
            t = t.substring(0, cut).trim();
        }
        if (t.isEmpty()) {
            t = "(붙여 넣은 내용)";
        }
        return t.length() > max ? t.substring(0, max).trim() + "…" : t;
    }

    private static final java.util.regex.Pattern ACK = java.util.regex.Pattern.compile(
            "^(ㅇ+|ㅇㅋ|ㄱ+|다\\s*ㄱ+|ok|okay|네|넵|응|좋아|그래|계속|진행|진행해|이어서\\s*해)([,\\s]+(ㅇ+|ㅇㅋ|ㄱ+|다\\s*ㄱ+|ok|okay|네|넵|응|좋아|그래|계속|진행|진행해|이어서\\s*해))*[.!~ ]*$",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    static final int KEY_REQUESTS = 8;

    /**
     * 세션 안 요청의 핵심만: 요청마다 첫 문장 한 줄, "ㅇㅇ"·"ㄱ" 같은 맞장구, 셸 명령 기록, 바로 앞과 같은 요청은 뺀다.
     * 많으면 처음 3개와 마지막 5개만 남기고 가운데는 개수로만 (AI 답은 담지 않는다).
     * text: 화면용 한 줄, full: "AI가 틀렸어요" 이슈에 넣을 요청 원문(최대 300자)
     */
    public static List<Map<String, Object>> keyRequests(List<String> prompts) {
        List<Map<String, Object>> all = new ArrayList<Map<String, Object>>();
        String prev = null;
        for (String p : prompts) {
            String line = summarizePrompt(p, 70);
            // "<bash-input>" 같은 직접 친 셸 명령·대화 이어 쓰기 안내는 사람이 한 요청이 아니다
            if (p.trim().startsWith("<") || ACK.matcher(p.trim()).matches() || line.equals(prev)) {
                continue;
            }
            prev = line;
            Map<String, Object> r = new LinkedHashMap<String, Object>();
            r.put("text", line);
            r.put("full", p.length() > 300 ? p.substring(0, 300) : p);
            all.add(r);
        }
        if (all.size() <= KEY_REQUESTS) {
            return all;
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(all.subList(0, 3));
        Map<String, Object> gap = new LinkedHashMap<String, Object>();
        gap.put("skipped", all.size() - KEY_REQUESTS);
        out.add(gap);
        out.addAll(all.subList(all.size() - (KEY_REQUESTS - 3), all.size()));
        return out;
    }

    /** 스킬 id → 한글 이름 (활동 요약에 씀) */
    private Map<String, String> skillNames() {
        Map<String, String> m = new LinkedHashMap<String, String>();
        try {
            for (String name : new Installer(env, null, true).repoSkills()) {
                m.put(name, displayName(body(env.skillSource(name).resolve("SKILL.md")), name));
            }
        } catch (IOException ignored) {
            // 이름을 못 읽으면 id 그대로
        }
        return m;
    }

    /** 한 줄 요약: 본문의 "> 요약:" 줄, 없으면 설명 첫 문장을 짧게 */
    static String summary(String body, String description) {
        for (String line : body.split("\\R")) {
            String t = line.trim();
            if (t.startsWith("> 요약:")) {
                return t.substring("> 요약:".length()).trim();
            }
        }
        String d = description;
        int dot = d.indexOf(". ");
        d = dot > 0 ? d.substring(0, dot) : d;
        return d.length() > 40 ? d.substring(0, 40) + "…" : d;
    }

    static String description(Path skillMd) throws IOException {
        String d = fullDescription(skillMd);
        int dot = d.indexOf(". ");
        return dot > 0 ? d.substring(0, dot + 1) : d;
    }

    static String fullDescription(Path skillMd) throws IOException {
        if (!Files.exists(skillMd)) {
            return "";
        }
        String text = new String(Files.readAllBytes(skillMd), StandardCharsets.UTF_8);
        int i = text.indexOf("description:");
        if (i < 0) {
            return "";
        }
        String rest = text.substring(i + "description:".length());
        StringBuilder sb = new StringBuilder();
        for (String line : rest.split("\\R")) {
            if (sb.length() > 0 && (line.startsWith("---") || line.matches("^[A-Za-z0-9_-]+:.*"))) {
                break;
            }
            sb.append(' ').append(line.trim());
        }
        return sb.toString().trim();
    }

    /** CHANGELOG.md 최근 절 4개 */
    private List<Map<String, Object>> news() throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Path f = env.repoDir().resolve("CHANGELOG.md");
        if (!Files.exists(f)) {
            return out;
        }
        Map<String, Object> cur = null;
        for (String line : new String(Files.readAllBytes(f), StandardCharsets.UTF_8).split("\\R")) {
            if (line.startsWith("## ")) {
                if (out.size() == 4) {
                    break;
                }
                String head = line.substring(3).trim();
                cur = new LinkedHashMap<String, Object>();
                int sp = head.indexOf(' ');
                cur.put("version", sp > 0 ? head.substring(0, sp) : head);
                cur.put("date", sp > 0 ? head.substring(sp).replaceAll("[()\\s]", "") : "");
                cur.put("items", new ArrayList<String>());
                out.add(cur);
            } else if (cur != null && line.startsWith("- ")) {
                @SuppressWarnings("unchecked")
                List<String> items = (List<String>) cur.get("items");
                items.add(line.substring(2));
            }
        }
        return out;
    }

    private List<Map<String, Object>> activity(List<SessionLog.Session> sessions) throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Path f : improvementFiles()) {
            JsonNode c = JSON.readTree(f.toFile());
            Map<String, Object> a = new LinkedHashMap<String, Object>();
            a.put("kind", "improve");
            a.put("title", c.path("title").asText());
            List<String> bits = new ArrayList<String>();
            for (JsonNode r : c.path("results")) {
                if (bits.size() == 2) break;
                bits.add(r.path("metric").asText() + " " + num(r.path("before")) + " → " + num(r.path("after")) + r.path("unit").asText());
            }
            a.put("detail", String.join(" · ", bits));
            a.put("summary", "성능 개선 · " + c.path("title").asText());
            // 정렬이 세션 시각과 맞도록 comparison.json을 만든 시각(ISO)을 쓴다
            a.put("time", java.time.Instant.ofEpochMilli(Files.getLastModifiedTime(f).toMillis()).toString());
            a.put("project", f.getParent().getParent().getParent().getParent().getFileName().toString());
            out.add(a);
        }
        com.fasterxml.jackson.databind.node.ObjectNode ratings = new Ratings(env).all();
        Map<String, String> names = skillNames();
        for (SessionLog.Session s : sessions) {
            Map<String, Object> a = new LinkedHashMap<String, Object>();
            a.put("kind", "ai");
            a.put("id", s.id);
            a.put("skills", new ArrayList<String>(s.skills));
            a.put("rating", ratings.path(s.id).path("rating").asText(null));
            a.put("title", s.title.isEmpty() ? s.firstPrompt : s.title);
            List<String> used = new ArrayList<String>();
            for (String sk : s.skills) {
                String k = sk.contains(":") ? sk.substring(sk.lastIndexOf(':') + 1) : sk;
                used.add(names.containsKey(k) ? names.get(k) : k);
            }
            String gist = s.title.isEmpty() ? summarizePrompt(s.firstPrompt, 40) : summarizePrompt(s.title, 40);
            a.put("summary", (used.isEmpty() ? "" : String.join("·", used) + " · ") + gist);
            a.put("detail", summarizePrompt(s.firstPrompt, 200));
            a.put("requests", keyRequests(s.promptTexts));
            a.put("meta", (used.isEmpty() ? "스킬 안 씀" : "쓴 스킬: " + String.join(", ", used)) + " · 요청 " + s.prompts + "개");
            a.put("time", s.end == null ? s.start : s.end);   // 마지막으로 활동한 시각 (이어 쓴 대화가 위로)
            a.put("project", s.project);
            out.add(a);
        }
        out.sort((x, y) -> String.valueOf(y.get("time")).compareTo(String.valueOf(x.get("time"))));
        return out.size() > 30 ? new ArrayList<Map<String, Object>>(out.subList(0, 30)) : out;
    }

    private static String num(JsonNode n) {
        double d = n.asDouble();
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    /** ~/.kit/ui.json 의 "improvements" 에 적힌 폴더 아래 comparison.json (예: 프로젝트의 docs/evidence) */
    private List<Path> improvementFiles() throws IOException {
        List<Path> out = new ArrayList<Path>();
        Path cfg = env.kitDir().resolve("ui.json");
        if (!Files.exists(cfg)) {
            return out;
        }
        for (JsonNode dir : JSON.readTree(cfg.toFile()).path("improvements")) {
            String raw = dir.asText().replaceFirst("^~", env.home().toString());
            Path base = env.home().getFileSystem().getPath(raw);
            if (!Files.isDirectory(base)) {
                continue;
            }
            try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(base)) {
                for (Path d : ds) {
                    Path c = d.resolve("comparison.json");
                    if (Files.exists(c)) {
                        out.add(c);
                    }
                }
            }
        }
        return out;
    }

    /** 레포의 ai-corrections.json (사람이 등록) + 세션 기록에서 2번 이상 실패한 명령 (자동 발견) */
    private List<Map<String, Object>> notes(List<SessionLog.Session> sessions) throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Path f = env.repoDir().resolve("evals").resolve("ai-corrections.json");
        if (Files.exists(f)) {
            for (JsonNode c : JSON.readTree(f.toFile()).path("items")) {
                Map<String, Object> n = new LinkedHashMap<String, Object>();
                n.put("source", "manual");
                n.put("text", c.path("ai_said").asText());
                n.put("actual", c.path("actual").asText());
                n.put("reflected", c.hasNonNull("fixed_in_skill") && !c.path("fixed_in_skill").asText().isEmpty());
                out.add(n);
            }
        }
        // 오류 아카이브 (대화 중 에이전트가 초안을 쓰고 사람이 고쳐 남긴 것, 화면에서 남긴 것)
        java.util.Set<String> archived = new java.util.HashSet<String>();
        List<Map<String, Object>> fromArchive = new ArrayList<Map<String, Object>>();
        for (JsonNode e : new kit.core.ErrorArchive(env).list()) {
            Map<String, Object> n = new LinkedHashMap<String, Object>();
            n.put("source", "agent".equals(e.path("source").asText()) ? "agent" : "manual");
            n.put("text", e.path("wrong").asText());
            n.put("actual", e.path("truth").asText());
            n.put("request", e.path("request").asText());
            n.put("evidence", e.path("evidence").asText());
            n.put("skill", e.path("skill").asText());
            n.put("project", e.path("project").asText());
            n.put("time", e.path("time").asText());
            n.put("reflected", false);
            fromArchive.add(n);
            if (!e.path("session").asText().isEmpty()) {
                archived.add(e.path("session").asText());
            }
        }
        java.util.Iterator<Map.Entry<String, JsonNode>> it = new Ratings(env).all().fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> en = it.next();
            JsonNode r = en.getValue();
            if ("wrong".equals(r.path("rating").asText()) && !archived.contains(en.getKey())) {
                Map<String, Object> n = new LinkedHashMap<String, Object>();
                n.put("source", "manual");
                n.put("text", r.path("skill").asText("") + " 결과가 틀림 (내가 표시)");
                n.put("actual", r.path("note").asText(""));
                n.put("reflected", false);
                out.add(0, n);
            }
        }
        out.addAll(0, fromArchive);
        Map<String, Integer> failed = new HashMap<String, Integer>();
        for (SessionLog.Session s : sessions) {
            for (Map.Entry<String, Integer> e : s.failedCommands.entrySet()) {
                Integer n = failed.get(e.getKey());
                failed.put(e.getKey(), (n == null ? 0 : n) + e.getValue());
            }
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<Map.Entry<String, Integer>>(failed.entrySet());
        sorted.sort((a, b) -> b.getValue() - a.getValue());
        for (Map.Entry<String, Integer> e : sorted) {
            if (e.getValue() < 2 || out.size() >= fromArchive.size() + 8) {
                break;
            }
            Map<String, Object> n = new HashMap<String, Object>();
            n.put("source", "auto");
            n.put("text", e.getKey() + " — " + e.getValue() + "번 실패");
            n.put("reflected", false);
            out.add(n);
        }
        return out;
    }

    /** 지표는 최근 대화 프로젝트만이 아니라 모니터링 줄에 보이는 폴더(태스크 폴더 포함)에서도 고를 수 있게 */
    private static List<Map<String, Object>> withWatchDirs(List<Map<String, Object>> projects, List<Map<String, Object>> watch) throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(projects);
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (Map<String, Object> p : projects) {
            seen.add(String.valueOf(p.get("path")));
        }
        for (Map<String, Object> w : watch) {
            String dir = (String) w.get("dir");
            if (!Boolean.TRUE.equals(w.get("prom")) || !seen.add(dir)) {
                continue;
            }
            Map<String, Object> p = new LinkedHashMap<String, Object>();
            p.put("name", java.nio.file.Paths.get(dir).getFileName().toString());
            p.put("path", dir);
            p.put("prometheus", kit.core.AlertWatch.projectEnv(java.nio.file.Paths.get(dir)).get("PROM_URL"));
            out.add(p);
        }
        return out;
    }

    /** kit watch 가 남긴 자동 분석 결과 (~/.kit/alerts/*.md, 최근 것부터) */
    private List<Map<String, Object>> alerts(int limit) throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Path dir = env.kitDir().resolve("alerts");
        if (!Files.isDirectory(dir)) {
            return out;
        }
        List<Path> files = new ArrayList<Path>();
        try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.md")) {
            for (Path f : ds) {
                files.add(f);
            }
        }
        files.sort((x, y) -> y.getFileName().toString().compareTo(x.getFileName().toString()));
        for (Path f : files.subList(0, Math.min(limit, files.size()))) {
            String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
            out.add(alertItem(f.getFileName().toString(), text));
        }
        return out;
    }

    public static Map<String, Object> alertItem(String fileName, String text) {
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        String title = "자동 분석";
        String summary = "";
        String cause = "";
        String meta = "";
        String section = "";
        StringBuilder sum = new StringBuilder();
        for (String line : text.split("\\R")) {
            if (line.startsWith("# 자동 분석:")) {
                title = line.substring("# 자동 분석:".length()).trim();
            } else if (line.startsWith("> ") && meta.isEmpty()) {
                meta = line.substring(2).trim();
            } else if (line.startsWith("## ")) {
                section = line.substring(3).trim();
            } else if (line.startsWith("### 1.") && cause.isEmpty()) {
                cause = line.substring(6).replaceAll("\\s+—\\s+가능성.*$", "").replace("`", "").trim();
            } else if (section.startsWith("요약") && !line.trim().isEmpty() && sum.length() < 600) {
                sum.append(sum.length() == 0 ? "" : " ").append(line.trim());
            }
        }
        summary = sum.toString().replace("**", "");
        String stamp = fileName.length() >= 15 ? fileName.substring(0, 15) : "";   // yyyyMMdd-HHmmss
        String time = null;
        if (stamp.matches("\\d{8}-\\d{6}")) {
            time = stamp.substring(0, 4) + "-" + stamp.substring(4, 6) + "-" + stamp.substring(6, 8) + "T"
                    + stamp.substring(9, 11) + ":" + stamp.substring(11, 13) + ":" + stamp.substring(13, 15);
        }
        java.util.regex.Matcher pm = java.util.regex.Pattern.compile("프로젝트 (\\S+)").matcher(meta);
        String project = pm.find() ? pm.group(1).replaceAll("[/\\\\]+$", "").replaceAll("^.*[/\\\\]", "") : "";
        a.put("file", fileName);
        a.put("title", title);
        a.put("project", project);
        a.put("time", time);
        a.put("meta", meta);
        a.put("cause", cause);
        a.put("summary", summary);
        a.put("body", text.length() > 60000 ? text.substring(0, 60000) : text);
        return a;
    }

    private static volatile long lastFetch;
    private static volatile boolean fetching;

    /** 받아 둔 저장소에 GitHub의 새 태그를 가져온다. 끝나면 화면이 다시 읽어 "업데이트가 나왔어요"를 보여 준다 */
    static void fetchInBackground(Path repo) {
        long now = System.currentTimeMillis();
        if (fetching || now - lastFetch < 5 * 60_000L) {
            return;
        }
        fetching = true;
        Thread t = new Thread(() -> {
            try {
                Git.run(repo, "fetch", "--quiet", "--tags", "origin");
            } catch (Exception ignored) {
                // 오프라인이면 받아 둔 것만으로 보여 준다
            } finally {
                lastFetch = System.currentTimeMillis();
                fetching = false;
            }
        }, "kit-fetch");
        t.setDaemon(true);
        t.start();
    }

    /** 팀 이름·관리자·팀원 (나 표시). 팀 정보 파일이 없으면 null */
    private Map<String, Object> team(Profile profile) {
        kit.core.Team t = kit.core.Team.read(env);
        if (t == null) {
            return null;
        }
        String me = profile == null ? null : profile.name;
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("name", t.name);
        List<Map<String, Object>> members = new ArrayList<Map<String, Object>>();
        boolean joined = false;
        for (kit.core.Team.Member x : t.members) {
            Map<String, Object> e = new LinkedHashMap<String, Object>();
            e.put("name", x.name);
            e.put("github", x.github);
            e.put("admin", x.admin);
            boolean mine = me != null && x.name.equalsIgnoreCase(me.trim());
            joined |= mine;
            e.put("me", mine);
            members.add(e);
        }
        m.put("members", members);
        m.put("joined", joined);
        m.put("repo", new TeamSetup(env).connectedRepo());
        List<Map<String, Object>> projects = new ArrayList<Map<String, Object>>();
        for (String f : new String[]{"team.json", kit.core.Team.PATH}) {
            Path file = env.teamRepoDir().resolve(f);
            if (Files.isRegularFile(file)) {
                try {
                    for (JsonNode p : JSON.readTree(file.toFile()).path("projects")) {
                        Map<String, Object> e = new LinkedHashMap<String, Object>();
                        e.put("name", p.path("name").asText(""));
                        e.put("url", p.path("url").asText(""));
                        projects.add(e);
                    }
                } catch (IOException ignored) {
                    // 팀 정보는 위에서 읽었으니 프로젝트 목록만 비운다
                }
                break;
            }
        }
        m.put("projects", projects);
        return m;
    }

    /** 연결한 팀마다 팀원·프로젝트. 프로젝트는 이 PC에서 연결한 폴더의 저장소 주소와 맞춰 로컬 경로를 붙인다 */
    private List<Map<String, Object>> teams(Profile profile) throws IOException {
        Map<String, String> local = new LinkedHashMap<String, String>();
        for (JsonNode n : uiState().path("linkedProjects")) {
            Path dir = java.nio.file.Paths.get(n.asText(""));
            String full = Git.isRepo(dir) ? TeamSetup.fullName(Git.originUrl(dir)) : null;
            if (full != null) {
                local.put(full.toLowerCase(), dir.toString());
            }
        }
        String me = profile == null ? null : profile.name;
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Path dir : env.teamDirs()) {
            kit.core.Team t = kit.core.Team.readDir(dir);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            String full = TeamSetup.fullName(Git.originUrl(dir));
            m.put("repo", full);
            m.put("name", t != null && !t.name.isEmpty() ? t.name : full != null ? full.replaceFirst(".*/", "") : dir.getFileName().toString());
            m.put("primary", dir.equals(env.teamRepoDir()));
            List<Map<String, Object>> members = new ArrayList<Map<String, Object>>();
            if (t != null) {
                for (kit.core.Team.Member x : t.members) {
                    Map<String, Object> e = new LinkedHashMap<String, Object>();
                    e.put("name", x.name);
                    e.put("github", x.github);
                    e.put("admin", x.admin);
                    e.put("me", me != null && x.name.equalsIgnoreCase(me.trim()));
                    members.add(e);
                }
            }
            m.put("members", members);
            List<Map<String, Object>> projects = new ArrayList<Map<String, Object>>();
            for (String f : new String[]{"team.json", kit.core.Team.PATH}) {
                Path file = dir.resolve(f);
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                for (JsonNode p : JSON.readTree(file.toFile()).path("projects")) {
                    Map<String, Object> e = new LinkedHashMap<String, Object>();
                    String url = p.path("url").asText("");
                    String pf = TeamSetup.fullName(url);
                    e.put("name", p.path("name").asText(""));
                    e.put("url", url);
                    e.put("path", pf == null ? null : local.get(pf.toLowerCase()));
                    projects.add(e);
                }
                break;
            }
            m.put("projects", projects);
            out.add(m);
        }
        return out;
    }
}
