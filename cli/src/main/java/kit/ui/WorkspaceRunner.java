package kit.ui;

import kit.core.Git;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 워크스페이스: 세션마다 대화를 이어 가고, 업무에 단계가 있으면 단계를 하나씩 AI에게 보낸다.
 * 단계 경계는 이 엔진이 지킨다. 승인 지점에서는 다음 단계를 아예 시작하지 않고, 사람이 승인해야 이어 간다.
 * 상태: idle(단계 없음, 대화만) · ready · running · waiting(승인 대기) · failed · stopped · complete
 * 세션은 따로 실행되고 동시에 MAX_RUNNING개까지 돈다. isolation=worktree면 세션마다 git worktree(전용 폴더·브랜치)에서 일하고,
 * conflicts()가 세션끼리 같은 파일을 고쳤는지 본다.
 */
public final class WorkspaceRunner {

    /** AI 실행 방법. 기본은 화면 대화와 같은 ChatRunner(claude -p), 테스트는 가짜로 바꾼다 */
    public interface Agent {
        String start(String tool, String dir, String prompt, String sessionId, String permission) throws IOException;

        Map<String, Object> poll(String runId, int from);

        boolean stop(String runId);
    }

    public static final class Step {
        public String id;
        public String title = "";
        public boolean requiresApproval;
    }

    public static final class Config {
        public String id;
        public String task = "";
        public String goal = "";
        public String agent = "claude";
        public String branch = "";
        public String workingDirectory = "";
        public String permission = "read";
        public String approvalMode = "custom";
        /** shared: 작업 폴더에서 바로 · worktree: 세션 전용 git worktree */
        public String isolation = "shared";
        /** 이 세션이 맡은 GitHub Issue (0이면 없음). PR 본문에 Closes #번호로 이어 준다 */
        public int issueNumber;
        public String issueUrl = "";
        public List<Step> steps = new ArrayList<Step>();
    }

    public static final class State {
        public String status = "idle";
        public int done;
        public String sessionId;
        public String resumeStatus;
        public int dropped;
        public String updated;
        public String worktree;
        public String repoRoot;
        public String baseCommit;
        public String wtBranch;
        public String mergedAt;
        public String mergedInto;
        /** worktree를 만들 때 원래 폴더의 브랜치. PR의 base */
        public String baseBranch;
        public String prUrl;
        public List<Map<String, Object>> events = new ArrayList<Map<String, Object>>();
    }

    /** 확인이 필요한 시작 (승인 없이 끝까지 + 파일 수정 허용) */
    public static final class NeedsConfirm extends IllegalArgumentException {
        NeedsConfirm(String m) {
            super(m);
        }
    }

    static final int MAX_SESSIONS = 8;
    static final int MAX_RUNNING = 4;
    static final int MAX_EVENTS = 1500;

    private static final class Session {
        Config config;
        final State state;
        volatile String runId;
        volatile boolean stopRequested;
        String runKind;
        int runStep;

        Session(Config c, State s) {
            config = c;
            state = s;
        }
    }

    private final WorkspaceStore store;
    private final Agent agent;
    private final Map<String, Session> sessions = new ConcurrentHashMap<String, Session>();
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final Object slotLock = new Object();
    private volatile Map<String, Object> conflictCache;
    private volatile long conflictAt;
    GitHubWork github = new GitHubWork();
    long pollMillis = 300;

    public WorkspaceRunner(KitEnv env) {
        this(new WorkspaceStore(env.kitDir().resolve("workspace")), chatAgent(env));
    }

    WorkspaceRunner(WorkspaceStore store, Agent agent) {
        this.store = store;
        this.agent = agent;
        for (String id : store.ids()) {
            try {
                Session s = new Session(store.loadConfig(id), store.loadState(id));
                if ("running".equals(s.state.status)) {   // 화면을 끄면 실행도 끊긴다
                    s.state.status = "stopped";
                    log(s, "info", "화면이 다시 켜져서 멈춘 상태예요. 재개하면 이 단계를 다시 실행해요.");
                }
                sessions.put(id, s);
            } catch (IOException ignored) {
                // 깨진 세션 파일은 건너뛴다
            }
        }
    }

    static Agent chatAgent(final KitEnv env) {
        return new Agent() {
            public String start(String tool, String dir, String prompt, String sessionId, String permission) throws IOException {
                return new ChatRunner(env).sendWith(tool, dir, prompt, sessionId, permission);
            }

            public Map<String, Object> poll(String runId, int from) {
                return ChatRunner.poll(runId, from);
            }

            public boolean stop(String runId) {
                return ChatRunner.stop(runId);
            }
        };
    }

    // ---- 조회 ----

    public List<Map<String, Object>> list() {
        List<Session> all = new ArrayList<Session>(sessions.values());
        all.sort((a, b) -> a.config.id.compareTo(b.config.id));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Session s : all) {
            synchronized (s) {
                out.add(view(s));
            }
        }
        return out;
    }

    public Map<String, Object> poll(String id, int from) {
        Session s = get(id);
        synchronized (s) {
            Map<String, Object> v = view(s);
            int start = Math.max(0, Math.min(from - s.state.dropped, s.state.events.size()));
            v.put("events", new ArrayList<Map<String, Object>>(s.state.events.subList(start, s.state.events.size())));
            v.put("next", s.state.dropped + s.state.events.size());
            return v;
        }
    }

    private Map<String, Object> view(Session s) {
        Map<String, Object> v = new LinkedHashMap<String, Object>();
        v.put("config", s.config);
        v.put("status", s.state.status);
        v.put("done", s.state.done);
        v.put("total", s.config.steps.size());
        v.put("current", currentText(s));
        v.put("hasSession", s.state.sessionId != null);
        v.put("worktree", s.state.worktree);
        v.put("wtBranch", s.state.wtBranch);
        v.put("mergedAt", s.state.mergedAt);
        v.put("mergedInto", s.state.mergedInto);
        v.put("prUrl", s.state.prUrl);
        v.put("updated", s.state.updated);
        return v;
    }

    private static String currentText(Session s) {
        List<Step> st = s.config.steps;
        int d = s.state.done;
        switch (s.state.status) {
            case "waiting":
                return d > 0 && d <= st.size() ? "승인 필요 · " + st.get(d - 1).title : "승인 필요";
            case "complete":
                return "모든 단계 완료";
            case "running":
                return "chat".equals(s.runKind) ? "지시 처리 중" : d < st.size() ? "실행 중 · " + st.get(d).title : "실행 중";
            case "idle":
                return "대화만 (업무 단계 없음)";
            default:
                return d < st.size() ? "다음 · " + st.get(d).title : "";
        }
    }

    // ---- 만들기·설정 ----

    public Map<String, Object> create(String workingDirectory) throws IOException {
        if (sessions.size() >= MAX_SESSIONS) {
            throw new IllegalArgumentException("세션은 " + MAX_SESSIONS + "개까지 만들 수 있어요");
        }
        Config c = new Config();
        c.id = "ws-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + "-" + rand(2);
        c.task = "새 세션";
        String wd = workingDirectory == null ? "" : workingDirectory.trim();
        c.workingDirectory = !wd.isEmpty() && Paths.get(wd).isAbsolute() && Files.isDirectory(Paths.get(wd)) ? wd : "";
        Session s = new Session(c, new State());
        log(s, "info", "세션을 만들었어요. 바로 지시하거나, ⚙ 설정에서 업무와 단계를 정하세요.");
        sessions.put(c.id, s);
        persist(s);
        return view(s);
    }

    public Map<String, Object> save(String id, Config incoming) throws IOException {
        Session s = get(id);
        Config c = validate(incoming, s.config);
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("실행 중에는 설정을 바꿀 수 없어요. 먼저 중단하세요");
            }
            if (s.state.worktree != null && (!"worktree".equals(c.isolation) || !c.workingDirectory.equals(s.config.workingDirectory)
                    || !c.branch.equals(s.config.branch))) {
                throw new IllegalArgumentException("이 세션은 이미 worktree(" + s.state.wtBranch + ")에서 일하고 있어요. 작업 방식·폴더·브랜치를 바꾸려면 먼저 worktree를 정리하세요");
            }
            boolean planChanged = !plan(c).equals(plan(s.config));
            if (!c.agent.equals(s.config.agent) && s.state.sessionId != null) {   // 대화 기록은 도구마다 따로라 이어지지 않는다
                s.state.sessionId = null;
                log(s, "info", "AI 도구를 " + AgentEvents.name(c.agent) + "(으)로 바꿔서 새 대화로 시작해요.");
            }
            s.config = c;
            if (c.steps.isEmpty()) {
                s.state.status = "idle";
                s.state.done = 0;
            } else if ("idle".equals(s.state.status)) {
                s.state.status = "ready";
                s.state.done = 0;
            } else if (planChanged && (s.state.done > 0 || !"ready".equals(s.state.status))) {
                s.state.status = "ready";
                s.state.done = 0;
                log(s, "info", "실행 계획이 바뀌어서 단계를 처음부터 시작해요. 지금까지의 대화 맥락은 이어져요.");
            }
            log(s, "info", "설정을 저장했어요.");
            persist(s);
            return view(s);
        }
    }

    /**
     * 팀 공유: 내보낸 설정 파일(schemaVersion 1)을 받아 세션을 새로 만든다. 폴더 경로는 파일에 없으므로(".") 받는 사람이 고른 폴더를 쓴다.
     * 하나라도 틀리면 아무것도 만들지 않는다
     */
    public List<Map<String, Object>> importConfigs(String json, String workingDirectory) throws IOException {
        if (json != null && json.length() > 500_000) {
            throw new IllegalArgumentException("설정 파일이 너무 커요 (500KB까지)");
        }
        com.fasterxml.jackson.databind.JsonNode root;
        try {
            root = WorkspaceStore.JSON.readTree(json == null ? "" : json);
        } catch (IOException e) {
            throw new IllegalArgumentException("JSON 파일을 읽지 못했어요: " + e.getMessage());
        }
        if (root == null || root.path("schemaVersion").asInt(0) != 1 || !root.path("sessions").isArray()) {
            throw new IllegalArgumentException("키트에서 내보낸 설정 파일이 아니에요 (schemaVersion 1, sessions 필요)");
        }
        String wd = workingDirectory == null ? "" : workingDirectory.trim();
        if (wd.isEmpty() || !Paths.get(wd).isAbsolute() || !Files.isDirectory(Paths.get(wd))) {
            throw new IllegalArgumentException("설정을 적용할 프로젝트 폴더(전체 경로)를 고르세요");
        }
        int n = root.path("sessions").size();
        if (n == 0) {
            throw new IllegalArgumentException("파일에 세션이 없어요");
        }
        if (sessions.size() + n > MAX_SESSIONS) {
            throw new IllegalArgumentException("세션은 " + MAX_SESSIONS + "개까지예요. 지금 " + sessions.size() + "개라 " + n + "개를 더 만들 수 없어요");
        }
        List<Config> ready = new ArrayList<Config>();
        int i = 0;
        for (com.fasterxml.jackson.databind.JsonNode node : root.path("sessions")) {
            i++;
            Config in = WorkspaceStore.JSON.treeToValue(node, Config.class);
            in.workingDirectory = wd;
            Config old = new Config();
            old.id = "ws-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + "-" + rand(2);
            try {
                ready.add(validate(in, old));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(i + "번째 세션(" + (in.task == null ? "" : in.task) + "): " + e.getMessage());
            }
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Config c : ready) {
            State st = new State();
            st.status = c.steps.isEmpty() ? "idle" : "ready";
            Session s = new Session(c, st);
            log(s, "info", "가져온 설정이에요 (" + root.path("project").asText("공유 파일") + "). 단계와 권한을 확인한 뒤 실행하세요.");
            sessions.put(c.id, s);
            persist(s);
            out.add(view(s));
        }
        return out;
    }

    public void delete(String id) throws IOException {
        Session s = get(id);
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("실행 중인 세션은 지울 수 없어요. 먼저 중단하세요");
            }
            if (s.state.worktree != null) {
                removeWorktree(s);
            }
            sessions.remove(id);
            store.delete(id);
        }
    }

    static Config validate(Config in, Config old) {
        if (in == null) {
            throw new IllegalArgumentException("설정이 비어 있어요");
        }
        Config c = new Config();
        c.id = old.id;
        c.task = trim(in.task, 100, "업무 제목");
        if (c.task.isEmpty()) {
            throw new IllegalArgumentException("업무 제목을 입력하세요");
        }
        c.goal = trim(in.goal, 2000, "작업 목표");
        c.agent = in.agent == null ? "claude" : in.agent;
        if (!AgentEvents.TOOLS.contains(c.agent)) {
            throw new IllegalArgumentException("AI 도구는 claude, codex, gemini 중 하나예요");
        }
        c.branch = trim(in.branch, 120, "브랜치");
        c.workingDirectory = trim(in.workingDirectory, 1000, "작업 폴더");
        if (!c.workingDirectory.isEmpty()
                && (!Paths.get(c.workingDirectory).isAbsolute() || !Files.isDirectory(Paths.get(c.workingDirectory)))) {
            throw new IllegalArgumentException("작업 폴더는 이 PC에 있는 폴더의 전체 경로여야 해요: " + c.workingDirectory);
        }
        c.permission = in.permission == null ? "read" : in.permission;
        if (!c.permission.matches("read|edit|test")) {
            throw new IllegalArgumentException("권한은 read, edit, test 중 하나예요");
        }
        c.approvalMode = in.approvalMode == null ? "custom" : in.approvalMode;
        if (!c.approvalMode.matches("custom|all|end|none")) {
            throw new IllegalArgumentException("승인 방식은 custom, all, end, none 중 하나예요");
        }
        c.isolation = in.isolation == null ? "shared" : in.isolation;
        if (!c.isolation.matches("shared|worktree")) {
            throw new IllegalArgumentException("작업 방식은 shared, worktree 중 하나예요");
        }
        if ("worktree".equals(c.isolation) && !c.branch.isEmpty() && !c.branch.matches("[A-Za-z0-9._/-]{1,120}")) {
            throw new IllegalArgumentException("브랜치 이름에는 영문·숫자·. _ / - 만 쓸 수 있어요");
        }
        c.issueNumber = Math.max(0, in.issueNumber);
        c.issueUrl = in.issueUrl != null && in.issueUrl.matches("https://github\\.com/[\\w.-]+/[\\w.-]+/issues/\\d{1,9}") ? in.issueUrl : "";
        if (in.steps != null && in.steps.size() > 20) {
            throw new IllegalArgumentException("단계는 20개까지예요");
        }
        int n = 0;
        for (Step st : in.steps == null ? new ArrayList<Step>() : in.steps) {
            Step x = new Step();
            x.title = trim(st.title, 200, "단계 제목");
            if (x.title.isEmpty()) {
                throw new IllegalArgumentException("단계 제목을 모두 입력하세요");
            }
            x.id = st.id != null && st.id.matches("[A-Za-z0-9-]{1,40}") ? st.id : "s" + (++n) + "-" + rand(2);
            x.requiresApproval = st.requiresApproval;
            c.steps.add(x);
        }
        return c;
    }

    private static String plan(Config c) {
        StringBuilder sb = new StringBuilder(c.workingDirectory + "|" + c.permission + "|" + c.approvalMode + "|" + c.isolation + "|" + c.agent);
        for (Step s : c.steps) {
            sb.append('|').append(s.title).append(s.requiresApproval ? "*" : "");
        }
        return sb.toString();
    }

    /** 이 단계가 끝나면 사람 승인을 받아야 하는지 */
    static boolean gate(Config c, int index) {
        switch (c.approvalMode) {
            case "all":
                return true;
            case "end":
                return index == c.steps.size() - 1;
            case "none":
                return false;
            default:
                return index < c.steps.size() && c.steps.get(index).requiresApproval;
        }
    }

    // ---- 실행 ----

    public Map<String, Object> start(String id, boolean confirmed) {
        Session s = get(id);
        synchronized (s) {
            String st = s.state.status;
            if (s.config.steps.isEmpty()) {
                throw new IllegalArgumentException("단계가 없어요. ⚙ 설정에서 단계를 추가하거나 바로 지시하세요");
            }
            if (!st.matches("ready|stopped|failed|complete")) {
                throw new IllegalArgumentException("지금은 시작할 수 없어요 (" + st + ")");
            }
            if ("none".equals(s.config.approvalMode) && !"read".equals(s.config.permission) && !confirmed) {
                throw new NeedsConfirm("승인 없이 끝까지 진행하면서 파일 수정까지 허용돼 있어요. 중간 확인 없이 진행할까요?");
            }
            ensureSlot(s);
            if ("complete".equals(st)) {
                s.state.done = 0;
                log(s, "info", "처음 단계부터 다시 실행해요.");
            }
            runStep(s, s.state.done, null);
            return view(s);
        }
    }

    public Map<String, Object> approve(String id) {
        Session s = get(id);
        synchronized (s) {
            if (!"waiting".equals(s.state.status)) {
                throw new IllegalArgumentException("승인을 기다리는 단계가 없어요");
            }
            if (s.state.done < s.config.steps.size()) {
                ensureSlot(s);
            }
            log(s, "approved", "단계 " + s.state.done + " 승인");
            if (s.state.done >= s.config.steps.size()) {
                finish(s);
            } else {
                runStep(s, s.state.done, null);
            }
            return view(s);
        }
    }

    /** 승인 대기 중 수정 요청: 방금 끝난 단계를 사람 지시를 더해 다시 실행 */
    public Map<String, Object> revise(String id, String message) {
        Session s = get(id);
        String m = trim(message, 4000, "수정 요청");
        synchronized (s) {
            if (!"waiting".equals(s.state.status)) {
                throw new IllegalArgumentException("수정 요청은 승인을 기다릴 때만 할 수 있어요");
            }
            if (m.isEmpty()) {
                throw new IllegalArgumentException("무엇을 고칠지 적어 주세요");
            }
            ensureSlot(s);
            log(s, "me", m);
            s.state.done = Math.max(0, s.state.done - 1);
            runStep(s, s.state.done, m);
            return view(s);
        }
    }

    /** 자유 지시. 승인 대기 중이면 수정 요청으로 다룬다 */
    public Map<String, Object> send(String id, String message) {
        Session s = get(id);
        String m = trim(message, 4000, "지시");
        if (m.isEmpty()) {
            throw new IllegalArgumentException("지시가 비어 있어요");
        }
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("AI가 일하는 중이에요. 중단한 뒤 지시하세요");
            }
            if ("waiting".equals(s.state.status)) {
                return revise(id, m);
            }
            ensureSlot(s);
            log(s, "me", m);
            s.state.resumeStatus = s.state.status;
            s.runKind = "chat";
            s.runStep = -1;
            launch(s, m);
            return view(s);
        }
    }

    public Map<String, Object> stop(String id) {
        Session s = get(id);
        synchronized (s) {
            if (!"running".equals(s.state.status) || s.runId == null) {
                throw new IllegalArgumentException("실행 중이 아니에요");
            }
            s.stopRequested = true;
            agent.stop(s.runId);
            return view(s);
        }
    }

    private void runStep(Session s, int index, String feedback) {
        Step st = s.config.steps.get(index);
        s.runKind = "step";
        s.runStep = index;
        log(s, "step", "단계 " + (index + 1) + " 시작: " + st.title);
        launch(s, stepPrompt(s.config, index, feedback));
    }

    private void launch(final Session s, String prompt) {
        s.stopRequested = false;
        s.state.status = "running";
        active.add(s.config.id);
        try {
            String dir = runDir(s);
            s.runId = agent.start(s.config.agent, dir, prompt, s.state.sessionId, s.config.permission);
        } catch (IOException | IllegalArgumentException e) {
            s.runId = null;
            active.remove(s.config.id);
            log(s, "error", "AI를 실행하지 못했어요: " + e.getMessage());
            s.state.status = "chat".equals(s.runKind) ? orIdle(s.state.resumeStatus) : "failed";
            persist(s);
            return;
        }
        persist(s);
        final String runId = s.runId;
        Thread t = new Thread(() -> watch(s, runId), "kit-ws-" + s.config.id);
        t.setDaemon(true);
        t.start();
    }

    private void watch(Session s, String runId) {
        int next = 0;
        Map<String, Object> result = null;
        boolean errorAfterResult = false;
        while (true) {
            Map<String, Object> r = agent.poll(runId, next);
            synchronized (s) {
                if (!runId.equals(s.runId)) {
                    return;   // 다른 실행으로 넘어감
                }
                Object evs = r.get("events");
                if (evs instanceof List) {
                    for (Object o : (List<?>) evs) {
                        if (o instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> e = new LinkedHashMap<String, Object>((Map<String, Object>) o);
                            if ("result".equals(e.get("kind"))) {
                                result = e;
                                errorAfterResult = false;
                            } else if ("error".equals(e.get("kind")) && result != null) {
                                errorAfterResult = true;
                            }
                            add(s, e);
                        }
                    }
                }
                if (r.get("next") instanceof Number) {
                    next = ((Number) r.get("next")).intValue();
                }
                if (r.get("sessionId") instanceof String) {
                    s.state.sessionId = (String) r.get("sessionId");
                }
                if (Boolean.TRUE.equals(r.get("done"))) {
                    s.runId = null;
                    finishRun(s, result != null && Boolean.TRUE.equals(result.get("ok")) && !errorAfterResult, result);
                    return;
                }
            }
            try {
                Thread.sleep(pollMillis);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** 실행 하나가 끝났을 때 다음 상태를 정한다. 다음 단계를 시작하는 곳은 여기와 approve 뿐이다 */
    private void finishRun(Session s, boolean ok, Map<String, Object> result) {
        active.remove(s.config.id);   // 다음 단계로 바로 이어 가면 launch가 다시 넣는다
        conflictAt = 0;
        if (s.stopRequested) {
            s.stopRequested = false;
            s.state.status = "chat".equals(s.runKind) ? orIdle(s.state.resumeStatus) : "stopped";
            log(s, "info", "chat".equals(s.runKind) ? "지시를 중단했어요." : "단계 " + (s.runStep + 1) + "을 중단했어요. 재개하면 이 단계를 다시 실행해요.");
            persist(s);
            return;
        }
        if ("chat".equals(s.runKind)) {
            s.state.status = orIdle(s.state.resumeStatus);
            persist(s);
            return;
        }
        int index = s.runStep;
        if (!ok) {
            s.state.status = "failed";
            log(s, "error", "단계 " + (index + 1) + "이 끝나지 않았어요. 다시 실행하거나 지시를 보내 고칠 수 있어요.");
            persist(s);
            return;
        }
        s.state.done = index + 1;
        log(s, "stepdone", "단계 " + (index + 1) + " 완료: " + s.config.steps.get(index).title);
        Object denials = result == null ? null : result.get("denials");
        boolean denied = denials instanceof List && !((List<?>) denials).isEmpty();
        if (gate(s.config, index) || denied) {
            s.state.status = "waiting";
            log(s, "approval", denied ? "권한이 없어 막힌 작업이 있어요. 결과를 확인하고 승인하거나 수정 요청하세요."
                    : s.state.done >= s.config.steps.size() ? "마지막 단계예요. 결과를 확인하고 최종 승인하세요."
                    : "다음 단계로 가기 전에 결과를 확인하고 승인하세요.");
            persist(s);
        } else if (s.state.done >= s.config.steps.size()) {
            finish(s);
        } else {
            runStep(s, s.state.done, null);
        }
    }

    private void finish(Session s) {
        s.state.status = "complete";
        log(s, "complete", "모든 단계를 마쳤어요.");
        persist(s);
    }

    static String stepPrompt(Config c, int index, String feedback) {
        // 첫 줄이 AI 도구의 대화 제목(키트 History 제목)이 되므로 업무와 단계를 맨 앞에 둔다
        StringBuilder p = new StringBuilder(c.task + " · " + (index + 1) + "단계: " + c.steps.get(index).title + "\n");
        p.append("[팀 AI 키트 워크스페이스 · 단계 실행]\n");
        if (!c.goal.isEmpty()) {
            p.append("목표: ").append(c.goal).append('\n');
        }
        if (c.issueNumber > 0) {
            p.append("맡은 GitHub Issue: #").append(c.issueNumber).append(c.issueUrl.isEmpty() ? "" : " " + c.issueUrl).append('\n');
        }
        if ("worktree".equals(c.isolation)) {
            p.append("작업 위치: 이 세션 전용 git worktree (브랜치 ").append(c.branch.isEmpty() ? "kit/" + c.id : c.branch)
                    .append("). 다른 세션이 같은 저장소의 다른 worktree에서 동시에 일하고 있어요. 브랜치를 바꾸지 말고, 커밋은 지시가 있을 때만 하세요.\n");
        } else if (!c.branch.isEmpty()) {
            p.append("작업 브랜치: ").append(c.branch).append(" (브랜치를 바꾸거나 만들지 말고 지금 체크아웃된 상태에서 작업)\n");
        }
        p.append("\n전체 단계:\n");
        for (int i = 0; i < c.steps.size(); i++) {
            p.append(i + 1).append(". ").append(c.steps.get(i).title)
                    .append(i < index ? " (완료)" : i == index ? "  ← 지금" : "").append('\n');
        }
        p.append("\n지금은 ").append(index + 1).append("단계 \"").append(c.steps.get(index).title).append("\"만 진행하세요.\n")
                .append("- 다음 단계는 시작하지 마세요. 사람이 확인한 뒤 따로 지시해요.\n")
                .append("- 끝나면 이 단계에서 한 일과 결과(바꾼 파일, 확인한 것, 남은 문제)를 짧게 정리하세요.\n");
        if (feedback != null) {
            p.append("\n[사람의 수정 요청] 이 단계를 아래 요청대로 고쳐서 다시 하세요:\n").append(feedback).append('\n');
        }
        return p.toString();
    }

    // ---- 동시 실행 ----

    /** 새로 실행을 시작할 자리가 있는지. 이미 이 세션이 돌고 있으면 그대로 */
    private void ensureSlot(Session s) {
        synchronized (slotLock) {
            if (!active.contains(s.config.id) && active.size() >= MAX_RUNNING) {
                throw new IllegalArgumentException("동시에 실행할 수 있는 세션은 " + MAX_RUNNING + "개예요. 다른 세션이 끝나거나 중단한 뒤 시작하세요");
            }
        }
    }

    public int running() {
        return active.size();
    }

    // ---- worktree ----

    /** AI가 일할 폴더. worktree 방식이면 처음 실행할 때 세션 전용 worktree를 만든다 */
    private String runDir(Session s) throws IOException {
        String wd = s.config.workingDirectory;
        if (wd.isEmpty()) {
            throw new IllegalArgumentException("작업 폴더를 먼저 정하세요 (⚙ 설정)");
        }
        if (!"worktree".equals(s.config.isolation)) {
            return wd;
        }
        if (s.state.worktree == null || !Files.isDirectory(Paths.get(s.state.worktree))) {
            createWorktree(s);
        }
        Path root = Paths.get(s.state.repoRoot);
        Path rel = root.relativize(Paths.get(wd).toRealPath());
        return Paths.get(s.state.worktree).resolve(rel).toString();
    }

    private void createWorktree(Session s) throws IOException {
        Path wd = Paths.get(s.config.workingDirectory);
        Git.Result top = Git.run(wd, "rev-parse", "--show-toplevel");
        if (!top.ok()) {
            throw new IllegalArgumentException("작업 폴더가 git 저장소가 아니라 worktree를 만들 수 없어요. 작업 방식을 '원래 폴더에서 바로'로 바꾸세요");
        }
        Path root = Paths.get(lastLine(top.out)).toRealPath();
        String branch = s.config.branch.isEmpty() ? "kit/" + s.config.id : s.config.branch;
        Path wt = store.dir().resolve("worktrees").resolve(s.config.id).toAbsolutePath().normalize();
        if (Files.exists(wt)) {
            Git.run(root, "worktree", "prune");
            if (Files.exists(wt)) {
                throw new IllegalArgumentException("worktree 폴더가 이미 있어요. 직접 확인해 주세요: " + wt);
            }
        }
        Files.createDirectories(wt.getParent());
        boolean exists = Git.run(root, "rev-parse", "--verify", "--quiet", "refs/heads/" + branch).ok();
        Git.Result r = exists ? Git.run(root, "worktree", "add", wt.toString(), branch)
                : Git.run(root, "worktree", "add", "-b", branch, wt.toString(), "HEAD");
        if (!r.ok()) {
            throw new IllegalArgumentException("worktree를 만들지 못했어요 (" + lastLine(r.out) + "). 다른 곳에서 쓰는 브랜치면 브랜치 칸을 비우거나 새 이름을 쓰세요");
        }
        s.state.worktree = wt.toString();
        s.state.repoRoot = root.toString();
        s.state.wtBranch = branch;
        s.state.baseBranch = currentBranch(root);
        s.state.baseCommit = lastLine(Git.runOrThrow(wt, "rev-parse", "HEAD").out);
        if (s.state.sessionId != null) {   // Claude 대화는 폴더별로 저장돼서 새 폴더에서는 이어지지 않는다
            s.state.sessionId = null;
            log(s, "info", "작업 폴더가 바뀌어 새 대화로 시작해요.");
        }
        log(s, "info", "이 세션 전용 worktree를 만들었어요 · 브랜치 " + branch + (exists ? " (있던 브랜치)" : " (새 브랜치)") + " · " + wt);
    }

    // ---- 변경 보기 · 합치기 ----

    static final int MAX_DIFF = 300_000;

    /** worktree 세션이 base 이후 바꾼 것: 파일별 줄 수와 diff. 새 파일(아직 git에 안 올린 것)도 내용을 보여 준다 */
    public Map<String, Object> changes(String id) throws IOException {
        Session s = get(id);
        String wt, base;
        synchronized (s) {
            if (s.state.worktree == null) {
                throw new IllegalArgumentException("worktree 세션만 변경 사항을 볼 수 있어요");
            }
            wt = s.state.worktree;
            base = s.state.baseCommit;
        }
        Path dir = Paths.get(wt);
        List<Map<String, Object>> files = new ArrayList<Map<String, Object>>();
        Git.Result num = Git.run(dir, "-c", "core.quotepath=false", "diff", "--numstat", base);
        for (String line : lines(num)) {
            String[] f = line.split("\t", 3);
            if (f.length == 3) {
                files.add(file(f[2], f[0], f[1], "modified"));
            }
        }
        StringBuilder diff = new StringBuilder(lines(num).isEmpty() ? "" : Git.run(dir, "-c", "core.quotepath=false", "diff", base).out);
        for (String f : lines(Git.run(dir, "-c", "core.quotepath=false", "ls-files", "--others", "--exclude-standard"))) {
            Path p = dir.resolve(f);
            byte[] b = Files.size(p) > 200_000 ? null : Files.readAllBytes(p);
            boolean binary = b == null || new String(b, 0, Math.min(b.length, 8000), "ISO-8859-1").indexOf('\0') >= 0;
            String text = binary ? "" : new String(b, "UTF-8");
            String[] ls = text.isEmpty() ? new String[0] : text.split("\\R", -1);
            int n = ls.length > 0 && ls[ls.length - 1].isEmpty() ? ls.length - 1 : ls.length;
            files.add(file(f, binary ? "-" : String.valueOf(n), "0", "new"));
            diff.append("새 파일 ").append(f).append('\n');
            if (binary) {
                diff.append("(바이너리이거나 큰 파일이라 내용을 보여 주지 않아요)\n");
            } else {
                for (int i = 0; i < n; i++) {
                    diff.append('+').append(ls[i]).append('\n');
                }
            }
        }
        boolean cut = diff.length() > MAX_DIFF;
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("branch", s.state.wtBranch);
        out.put("target", currentBranch(Paths.get(s.state.repoRoot)));
        out.put("files", files);
        out.put("diff", cut ? diff.substring(0, MAX_DIFF) : diff.toString());
        out.put("truncated", cut);
        out.put("uncommitted", !lines(Git.run(dir, "status", "--porcelain")).isEmpty());
        return out;
    }

    /**
     * 세션 브랜치를 원래 폴더에 체크아웃된 브랜치로 합친다 (merge --no-ff).
     * 커밋 안 한 변경은 세션 브랜치에 먼저 커밋한다. 충돌이 나면 merge --abort 로 원래 폴더를 합치기 전 그대로 돌려놓는다.
     */
    public Map<String, Object> merge(String id, String message, boolean confirmed) throws IOException {
        Session s = get(id);
        String msg = trim(message, 500, "커밋 메시지");
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("실행 중에는 합칠 수 없어요. 끝나거나 중단한 뒤 하세요");
            }
            if (s.state.worktree == null) {
                throw new IllegalArgumentException("worktree 세션만 합칠 수 있어요");
            }
            Path wt = Paths.get(s.state.worktree), root = Paths.get(s.state.repoRoot);
            String target = currentBranch(root);
            if (target == null) {
                throw new IllegalArgumentException("원래 폴더가 특정 브랜치에 있지 않아요(detached HEAD). 합칠 브랜치를 체크아웃한 뒤 하세요");
            }
            for (Session o : sessions.values()) {
                if (o != s && "running".equals(o.state.status) && !"worktree".equals(o.config.isolation)
                        && !o.config.workingDirectory.isEmpty() && norm(o.config.workingDirectory).startsWith(norm(root.toString()))) {
                    throw new IllegalArgumentException("원래 폴더에서 직접 일하는 세션이 실행 중이에요. 끝난 뒤 합치세요");
                }
            }
            boolean dirty = !lines(Git.run(wt, "status", "--porcelain")).isEmpty();
            int ahead = count(Git.run(root, "rev-list", "--count", target + ".." + s.state.wtBranch));
            if (!dirty && ahead == 0) {
                throw new IllegalArgumentException("합칠 변경이 없어요");
            }
            if (dirty && msg.isEmpty()) {
                throw new IllegalArgumentException("커밋 메시지를 적어 주세요");
            }
            if (!confirmed) {
                throw new NeedsConfirm("브랜치 " + s.state.wtBranch + "의 변경을 원래 폴더의 " + target + " 브랜치에 합칠까요?"
                        + (dirty ? "\n커밋하지 않은 변경은 먼저 \"" + msg + "\"로 세션 브랜치에 커밋해요." : "")
                        + "\n푸시는 하지 않아요.");
            }
            if (dirty) {
                Git.Result add = Git.run(wt, "add", "-A");
                Git.Result c = add.ok() ? Git.run(wt, "commit", "-q", "-m", msg) : add;
                if (!c.ok()) {
                    throw new IllegalArgumentException("세션 브랜치에 커밋하지 못했어요: " + lastLine(c.out));
                }
                log(s, "info", "변경을 세션 브랜치 " + s.state.wtBranch + "에 커밋했어요: " + msg);
            }
            String head = lastLine(Git.runOrThrow(wt, "rev-parse", "HEAD").out);
            Git.Result m = Git.run(root, "merge", "--no-ff", "--no-edit", "-m",
                    "Merge " + s.state.wtBranch + (msg.isEmpty() ? "" : ": " + msg), s.state.wtBranch);
            if (!m.ok()) {
                List<String> conflicted = lines(Git.run(root, "-c", "core.quotepath=false", "diff", "--name-only", "--diff-filter=U"));
                boolean started = Files.exists(root.resolve(".git").resolve("MERGE_HEAD"))
                        || Git.run(root, "rev-parse", "-q", "--verify", "MERGE_HEAD").ok();
                if (started) {
                    Git.run(root, "merge", "--abort");
                }
                if (conflicted.isEmpty() && m.out.contains("would be overwritten")) {
                    List<String> local = new ArrayList<String>();
                    for (String l : m.out.split("\\R")) {
                        if (l.startsWith("\t")) {
                            local.add(l.trim());
                        }
                    }
                    log(s, "error", "원래 폴더에서 커밋하지 않은 변경과 겹쳐서 합치지 않았어요: " + String.join(", ", local));
                    persist(s);
                    throw new IllegalArgumentException("원래 폴더에 커밋하지 않은 변경이 있는 파일과 겹쳐서 합치지 않았어요: " + String.join(", ", local)
                            + ". 원래 폴더의 변경을 커밋하거나 치운 뒤 다시 하세요");
                }
                log(s, "error", "합치지 못했어요" + (conflicted.isEmpty() ? ": " + lastLine(m.out) : " · 충돌 파일: " + String.join(", ", conflicted)));
                persist(s);
                throw new IllegalArgumentException(conflicted.isEmpty()
                        ? "합치지 못했어요. 원래 폴더는 그대로예요: " + lastLine(m.out)
                        : "충돌이 나서 합치지 않았어요. 원래 폴더는 합치기 전 그대로예요" + (dirty ? " (변경은 세션 브랜치에 커밋해 뒀어요)" : "")
                        + ". 충돌 파일: " + String.join(", ", conflicted)
                        + " — 세션에 \"" + target + " 브랜치를 받아서 충돌을 풀어줘\"처럼 지시하거나 직접 합치세요");
            }
            s.state.baseCommit = head;   // 다음 변경 보기는 합친 뒤에 한 일만
            s.state.mergedAt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX").format(new Date());
            s.state.mergedInto = target;
            log(s, "complete", "브랜치 " + s.state.wtBranch + "를 " + target + "에 합쳤어요 (푸시는 안 함).");
            conflictAt = 0;
            persist(s);
            return view(s);
        }
    }

    // ---- GitHub Issue · PR ----

    /** 프로젝트 저장소에서 나한테 배정된 열린 Issue. 이미 세션으로 만든 Issue에는 그 세션 id를 붙인다 */
    public List<Map<String, Object>> myIssues(String dir) throws IOException {
        Path d = projectDir(dir);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (GitHubWork.Issue i : github.myIssues(d)) {
            Map<String, Object> m = GitHubWork.view(i);
            Session s = issueSession(dir, i.number);
            m.put("session", s == null ? null : s.config.id);
            out.add(m);
        }
        return out;
    }

    static final String[] ISSUE_STEPS = {
            "Issue 내용과 관련 코드를 파악하고 구현 계획 세우기",
            "구현",
            "테스트 작성·실행",
            "바뀐 내용과 남은 문제 정리 (PR 설명용)"};

    /** Issue 하나로 worktree 세션을 만든다. Step 초안과 자동 진행을 기본으로 채우고, 사람이 ⚙ 설정에서 고칠 수 있다 */
    public Map<String, Object> fromIssue(String dir, int number) throws IOException {
        Path d = projectDir(dir);
        if (number <= 0) {
            throw new IllegalArgumentException("Issue 번호가 잘못됐어요");
        }
        Session dup = issueSession(dir, number);
        if (dup != null) {
            throw new IllegalArgumentException("Issue #" + number + "로 만든 세션이 이미 있어요: " + dup.config.task);
        }
        if (sessions.size() >= MAX_SESSIONS) {
            throw new IllegalArgumentException("세션은 " + MAX_SESSIONS + "개까지 만들 수 있어요");
        }
        GitHubWork.Issue i = github.issue(d, number);
        Config in = new Config();
        in.task = cut("#" + i.number + " " + i.title, 100);
        in.goal = cut(i.body, 2000);
        in.workingDirectory = dir.trim();
        in.isolation = "worktree";
        in.branch = issueBranch(i.number, i.title);
        in.issueNumber = i.number;
        in.issueUrl = i.url;
        in.permission = "test";   // 세션 전용 worktree라 원래 폴더는 안전하다. 승인 없이 고치는 실행은 시작할 때 한 번 확인한다
        in.approvalMode = "none";
        for (String t : ISSUE_STEPS) {
            Step st = new Step();
            st.title = t;
            in.steps.add(st);
        }
        Config old = new Config();
        old.id = "ws-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + "-" + rand(2);
        Config c = validate(in, old);
        State st = new State();
        st.status = c.steps.isEmpty() ? "idle" : "ready";
        Session s = new Session(c, st);
        log(s, "info", "GitHub Issue #" + i.number + "로 만든 세션이에요. Step 초안을 확인하고 ▶ 실행하세요. 브랜치 " + c.branch + "에서 일해요.");
        sessions.put(c.id, s);
        persist(s);
        return view(s);
    }

    /** PR 올리기 전에 보여 줄 초안: 대상 브랜치, 제목, 본문(한 일·바뀐 파일·Closes #번호) */
    public Map<String, Object> prDraft(String id) throws IOException {
        Session s = get(id);
        Map<String, Object> ch = changes(id);
        synchronized (s) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> files = (List<Map<String, Object>>) ch.get("files");
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("base", prBase(s));
            out.put("head", s.state.wtBranch);
            out.put("title", prTitle(s.config));
            out.put("body", prBody(s.config, s.state.done, files));
            out.put("uncommitted", ch.get("uncommitted"));
            out.put("files", files.size());
            out.put("prUrl", s.state.prUrl);
            out.put("gh", github.loggedIn(Paths.get(s.state.worktree)));
            return out;
        }
    }

    /**
     * 세션 브랜치를 origin에 푸시하고 PR을 만든다. 이미 PR을 만들었으면 푸시만 한다 (열린 PR에 반영). 병합은 하지 않는다.
     * gh 로그인이 없거나 실패하면 내용이 채워진 PR 링크를 돌려준다 (사람이 열어서 만듦)
     */
    public Map<String, Object> openPr(String id, String title, String body, String message, boolean confirmed) throws IOException {
        Session s = get(id);
        String t = trim(title, 200, "PR 제목");
        String b = body == null ? "" : body.trim();
        if (b.length() > 60_000) {
            throw new IllegalArgumentException("PR 본문은 60000자까지예요");
        }
        String msg = trim(message, 500, "커밋 메시지");
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("실행 중에는 PR을 올릴 수 없어요. 끝나거나 중단한 뒤 하세요");
            }
            if (s.state.worktree == null) {
                throw new IllegalArgumentException("worktree 세션만 PR을 올릴 수 있어요");
            }
            Path wt = Paths.get(s.state.worktree), root = Paths.get(s.state.repoRoot);
            String head = s.state.wtBranch, base = prBase(s);
            if (base == null) {
                throw new IllegalArgumentException("PR 대상 브랜치를 알 수 없어요. 원래 폴더에서 브랜치를 체크아웃한 뒤 하세요");
            }
            if (base.equals(head)) {
                throw new IllegalArgumentException("세션 브랜치와 대상 브랜치가 같아요 (" + head + ")");
            }
            GitHubWork.requireGithub(root);
            boolean update = s.state.prUrl != null;
            if (!update && t.isEmpty()) {
                throw new IllegalArgumentException("PR 제목을 적어 주세요");
            }
            boolean dirty = !lines(Git.run(wt, "status", "--porcelain")).isEmpty();
            if (dirty && msg.isEmpty()) {
                throw new IllegalArgumentException("커밋 메시지를 적어 주세요");
            }
            String pushed = "refs/remotes/origin/" + head;   // PR이 있으면 이미 푸시한 것 이후의 커밋만 센다
            String since = update && Git.run(wt, "rev-parse", "--verify", "-q", pushed).ok() ? pushed : base;
            if (!dirty && count(Git.run(wt, "rev-list", "--count", since + ".." + head)) == 0) {
                throw new IllegalArgumentException("PR로 올릴 커밋이 없어요");
            }
            if (!confirmed) {
                throw new NeedsConfirm((update
                        ? "브랜치 " + head + "의 새 커밋을 origin에 푸시할까요? 열려 있는 PR에 반영돼요.\n" + s.state.prUrl
                        : "브랜치 " + head + "를 origin에 푸시하고 " + base + " 대상 PR을 만들까요?")
                        + (dirty ? "\n커밋하지 않은 변경은 먼저 \"" + msg + "\"로 세션 브랜치에 커밋해요." : "")
                        + "\n병합은 하지 않아요. 리뷰와 병합은 GitHub에서 해요.");
            }
            if (dirty) {
                Git.Result add = Git.run(wt, "add", "-A");
                Git.Result c = add.ok() ? Git.run(wt, "commit", "-q", "-m", msg) : add;
                if (!c.ok()) {
                    throw new IllegalArgumentException("세션 브랜치에 커밋하지 못했어요: " + lastLine(c.out));
                }
                log(s, "info", "변경을 세션 브랜치 " + head + "에 커밋했어요: " + msg);
            }
            Git.Result push = Git.run(wt, "push", "-u", "origin", head);
            if (!push.ok()) {
                log(s, "error", "푸시하지 못했어요: " + lastLine(push.out));
                persist(s);
                throw new IllegalArgumentException("푸시하지 못했어요 (" + lastLine(push.out) + "). 저장소 쓰기 권한과 로그인을 확인하세요");
            }
            log(s, "info", "브랜치 " + head + "를 origin에 푸시했어요.");
            String link = null;
            if (update) {
                log(s, "complete", "열려 있는 PR에 새 커밋을 반영했어요: " + s.state.prUrl);
            } else {
                String why = "gh 로그인이 안 돼 있어요";
                if (github.loggedIn(wt)) {
                    try {
                        s.state.prUrl = github.createPr(wt, base, head, t, b);
                    } catch (IllegalArgumentException e) {
                        why = e.getMessage();
                    }
                }
                if (s.state.prUrl != null) {
                    log(s, "complete", "PR을 만들었어요: " + s.state.prUrl + " (리뷰·병합은 GitHub에서)");
                } else {
                    link = GitHubWork.compareUrl(root, base, head, t, b);
                    log(s, "info", why + ". 브랜치는 푸시했으니 PR 링크를 열어 내용을 확인하고 만드세요.");
                }
            }
            persist(s);
            Map<String, Object> v = view(s);
            v.put("link", link);
            return v;
        }
    }

    private String prBase(Session s) throws IOException {
        return s.state.baseBranch != null ? s.state.baseBranch : s.state.repoRoot == null ? null : currentBranch(Paths.get(s.state.repoRoot));
    }

    static String prTitle(Config c) {
        return c.task.replaceFirst("^#" + c.issueNumber + "\\s+", "").trim();
    }

    static String prBody(Config c, int done, List<Map<String, Object>> files) {
        StringBuilder b = new StringBuilder();
        if (c.issueNumber <= 0 && !c.goal.isEmpty()) {   // Issue가 있으면 목표는 Issue 본문과 같아서 다시 쓰지 않는다
            b.append("## 목표\n").append(c.goal).append("\n\n");
        }
        if (!c.steps.isEmpty()) {
            b.append("## 한 일\n");
            for (int i = 0; i < c.steps.size(); i++) {
                b.append(i < done ? "- [x] " : "- [ ] ").append(c.steps.get(i).title).append('\n');
            }
            b.append('\n');
        }
        b.append("## 바뀐 파일 (").append(files.size()).append("개)\n");
        for (int i = 0; i < files.size() && i < 30; i++) {
            Map<String, Object> f = files.get(i);
            b.append("- `").append(f.get("path")).append("` +").append(f.get("added")).append(" −").append(f.get("removed"))
                    .append("new".equals(f.get("kind")) ? " (새 파일)" : "").append('\n');
        }
        if (files.size() > 30) {
            b.append("- 외 ").append(files.size() - 30).append("개\n");
        }
        if (c.issueNumber > 0) {
            b.append("\nCloses #").append(c.issueNumber).append('\n');
        }
        b.append("\n---\n팀 AI 키트 Workspace에서 ").append(AgentEvents.name(c.agent)).append("와 함께 작업한 PR이에요.\n");
        return b.toString();
    }

    static String issueBranch(int number, String title) {
        String slug = (title == null ? "" : title).toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() > 40) {
            slug = slug.substring(0, 40).replaceAll("-+$", "");
        }
        return "issue-" + number + (slug.isEmpty() ? "" : "-" + slug);
    }

    private Session issueSession(String dir, int number) {
        for (Session s : sessions.values()) {
            if (s.config.issueNumber == number && norm(s.config.workingDirectory).equals(norm(dir.trim()))) {
                return s;
            }
        }
        return null;
    }

    private static Path projectDir(String dir) {
        String d = dir == null ? "" : dir.trim();
        if (d.isEmpty() || !Paths.get(d).isAbsolute() || !Files.isDirectory(Paths.get(d))) {
            throw new IllegalArgumentException("프로젝트 폴더(전체 경로)를 먼저 고르세요");
        }
        return Paths.get(d);
    }

    private static String cut(String v, int max) {
        String t = v == null ? "" : v.trim();
        return t.length() > max ? t.substring(0, max - 1) + "…" : t;
    }

    private static String currentBranch(Path root) throws IOException {
        Git.Result r = Git.run(root, "symbolic-ref", "--short", "-q", "HEAD");
        return r.ok() && !r.out.isEmpty() ? lastLine(r.out) : null;
    }

    private static List<String> lines(Git.Result r) {
        List<String> out = new ArrayList<String>();
        if (r.ok()) {
            for (String l : r.out.split("\\R")) {
                if (!l.trim().isEmpty() && !l.startsWith("warning:")) {
                    out.add(l);
                }
            }
        }
        return out;
    }

    private static int count(Git.Result r) {
        try {
            return r.ok() ? Integer.parseInt(lastLine(r.out)) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Map<String, Object> file(String path, String added, String removed, String kind) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("path", path);
        f.put("added", added);
        f.put("removed", removed);
        f.put("kind", kind);
        return f;
    }

    /** worktree를 지운다. 커밋하지 않은 변경이 있으면 git이 거절하고, 그대로 알린다. 브랜치는 남긴다 */
    public Map<String, Object> cleanup(String id) throws IOException {
        Session s = get(id);
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("실행 중에는 정리할 수 없어요. 먼저 중단하세요");
            }
            if (s.state.worktree == null) {
                throw new IllegalArgumentException("이 세션에는 worktree가 없어요");
            }
            String branch = s.state.wtBranch;
            removeWorktree(s);
            log(s, "info", "worktree를 정리했어요. 브랜치 " + branch + "는 저장소에 남겨 뒀어요.");
            persist(s);
            return view(s);
        }
    }

    private void removeWorktree(Session s) throws IOException {
        Path root = Paths.get(s.state.repoRoot);
        if (Files.isDirectory(Paths.get(s.state.worktree))) {
            Git.Result r = Git.run(root, "worktree", "remove", s.state.worktree);
            if (!r.ok()) {
                throw new IllegalArgumentException("worktree에 커밋하지 않은 변경이 있어서 지우지 않았어요. 변경을 커밋하거나 옮긴 뒤 다시 하세요: " + s.state.worktree);
            }
        } else {
            Git.run(root, "worktree", "prune");
        }
        s.state.worktree = null;
        s.state.repoRoot = null;
        s.state.baseCommit = null;
        s.state.wtBranch = null;
        s.state.sessionId = null;
        conflictAt = 0;
    }

    // ---- 충돌 감지 ----

    /**
     * 세션끼리 겹치는 작업을 찾는다. 3초 동안은 같은 결과를 돌려준다.
     * files: 같은 저장소의 두 worktree 세션이 같은 파일을 고침 (합칠 때 충돌 후보)
     * main: worktree 세션이 고친 파일을 원래 폴더에서도 고치는 중
     * folder: 파일 수정이 허용된 세션 여럿이 같은 폴더를 함께 쓰고, 그중 하나 이상이 실행 중
     */
    public Map<String, Object> conflicts() {
        Map<String, Object> cached = conflictCache;
        if (cached != null && System.currentTimeMillis() - conflictAt < 3000) {
            return cached;
        }
        List<Session> all = new ArrayList<Session>(sessions.values());
        all.sort((a, b) -> a.config.id.compareTo(b.config.id));
        Map<String, Object> per = new LinkedHashMap<String, Object>();
        Map<String, Set<String>> changed = new LinkedHashMap<String, Set<String>>();
        Map<String, List<Session>> byRepo = new LinkedHashMap<String, List<Session>>();
        Map<String, List<Session>> byFolder = new LinkedHashMap<String, List<Session>>();
        for (Session s : all) {
            String wt, root, base, status, perm, wd, iso;
            synchronized (s) {
                wt = s.state.worktree;
                root = s.state.repoRoot;
                base = s.state.baseCommit;
                status = s.state.status;
                perm = s.config.permission;
                wd = s.config.workingDirectory;
                iso = s.config.isolation;
            }
            if (wt != null && Files.isDirectory(Paths.get(wt))) {
                Set<String> files = changedFiles(Paths.get(wt), base);
                changed.put(s.config.id, files);
                byRepo.computeIfAbsent(root, k -> new ArrayList<Session>()).add(s);
                Map<String, Object> v = new LinkedHashMap<String, Object>();
                v.put("count", files.size());
                v.put("files", first(files, 30));
                per.put(s.config.id, v);
            } else if (!"worktree".equals(iso) && !wd.isEmpty() && !"read".equals(perm)) {
                byFolder.computeIfAbsent(norm(wd), k -> new ArrayList<Session>()).add(s);
            }
            if ("running".equals(status)) {
                per.computeIfAbsent(s.config.id, k -> new LinkedHashMap<String, Object>());
            }
        }
        List<Map<String, Object>> alerts = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, List<Session>> e : byRepo.entrySet()) {
            List<Session> group = e.getValue();
            for (int i = 0; i < group.size(); i++) {
                for (int j = i + 1; j < group.size(); j++) {
                    Set<String> both = new TreeSet<String>(changed.get(group.get(i).config.id));
                    both.retainAll(changed.get(group.get(j).config.id));
                    if (!both.isEmpty()) {
                        alerts.add(alert("files", both, group.get(i).config.id, group.get(j).config.id));
                    }
                }
            }
            Set<String> main = changedFiles(Paths.get(e.getKey()), "HEAD");
            for (Session s : group) {
                Set<String> both = new TreeSet<String>(changed.get(s.config.id));
                both.retainAll(main);
                if (!both.isEmpty()) {
                    alerts.add(alert("main", both, s.config.id));
                }
            }
        }
        for (List<Session> group : byFolder.values()) {
            boolean anyRunning = false;
            for (Session s : group) {
                anyRunning |= "running".equals(s.state.status);
            }
            if (group.size() > 1 && anyRunning) {
                String[] ids = new String[group.size()];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = group.get(i).config.id;
                }
                alerts.add(alert("folder", Collections.<String>emptySet(), ids));
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("running", active.size());
        out.put("maxRunning", MAX_RUNNING);
        out.put("sessions", per);
        out.put("alerts", alerts);
        conflictCache = out;
        conflictAt = System.currentTimeMillis();
        return out;
    }

    /** base 이후 바뀐 파일(커밋한 것 + 아직 안 한 것 + 새 파일). 저장소 기준 경로 */
    static Set<String> changedFiles(Path dir, String base) {
        Set<String> out = new TreeSet<String>();
        try {
            Git.Result d = Git.run(dir, "-c", "core.quotepath=false", "diff", "--name-only", base == null ? "HEAD" : base);
            Git.Result u = Git.run(dir, "-c", "core.quotepath=false", "ls-files", "--others", "--exclude-standard");
            for (Git.Result r : new Git.Result[]{d, u}) {
                if (!r.ok()) {
                    continue;
                }
                for (String line : r.out.split("\\R")) {
                    String f = line.trim();
                    if (!f.isEmpty() && !f.startsWith("warning:")) {
                        out.add(f);
                    }
                }
            }
        } catch (IOException ignored) {
            // git이 없으면 비교하지 않는다
        }
        return out;
    }

    private static Map<String, Object> alert(String kind, Set<String> files, String... ids) {
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        a.put("kind", kind);
        List<String> list = new ArrayList<String>();
        Collections.addAll(list, ids);
        a.put("sessions", list);
        a.put("files", first(files, 10));
        a.put("count", files.size());
        return a;
    }

    private static List<String> first(Set<String> s, int n) {
        List<String> out = new ArrayList<String>();
        for (String x : s) {
            if (out.size() >= n) {
                break;
            }
            out.add(x);
        }
        return out;
    }

    private static String norm(String p) {
        try {
            return Paths.get(p).toRealPath().toString().toLowerCase(java.util.Locale.ROOT);
        } catch (IOException e) {
            return p;
        }
    }

    private static String lastLine(String out) {
        String[] l = out.trim().split("\\R");
        return l[l.length - 1].trim();
    }

    // ---- 도움 ----

    private Session get(String id) {
        Session s = WorkspaceStore.validId(id) ? sessions.get(id) : null;
        if (s == null) {
            throw new IllegalArgumentException("없는 세션이에요");
        }
        return s;
    }

    private static String orIdle(String status) {
        return status == null || "running".equals(status) ? "idle" : status;
    }

    private void log(Session s, String kind, String text) {
        Map<String, Object> e = new LinkedHashMap<String, Object>();
        e.put("kind", kind);
        e.put("text", text);
        add(s, e);
    }

    private static void add(Session s, Map<String, Object> e) {
        e.put("at", new SimpleDateFormat("HH:mm:ss").format(new Date()));
        s.state.events.add(e);
        if (s.state.events.size() > MAX_EVENTS) {
            int cut = 300;
            s.state.events.subList(0, cut).clear();
            s.state.dropped += cut;
        }
    }

    private void persist(Session s) {
        s.state.updated = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX").format(new Date());
        try {
            store.save(s.config, s.state);
        } catch (IOException ignored) {
            // 저장 실패는 실행을 막지 않는다. 다음 저장 때 다시 시도
        }
    }

    private static String trim(String v, int max, String name) {
        String t = v == null ? "" : v.trim();
        if (t.length() > max) {
            throw new IllegalArgumentException(name + "은(는) " + max + "자까지예요");
        }
        return t;
    }

    private static String rand(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }
}
