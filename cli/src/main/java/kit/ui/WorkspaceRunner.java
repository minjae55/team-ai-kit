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
import java.util.regex.Pattern;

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
        /** allow: 이 세션에서 사람이 허용한 명령 규칙 (Claude만 쓴다) */
        String start(String tool, String dir, String prompt, String sessionId, String permission, List<String> allow, String model) throws IOException;

        Map<String, Object> poll(String runId, int from);

        boolean stop(String runId);

        /** 실행 중 권한 질문에 답한다 (allow·always·deny). always면 기억할 규칙을 돌려준다 */
        default List<String> answer(String runId, String req, String decision) {
            throw new IllegalArgumentException("이 AI 도구는 실행 중에 권한을 묻지 않아요");
        }

        /** 실행 중에 "모두 허용"을 켜고 끈다 */
        default void allowAll(String runId, boolean on) {
        }
    }

    public static final class Step {
        public String id;
        public String title = "";
        public boolean requiresApproval;
        /** 비우면 세션 권한 */
        public String permission = "";
        /** 비우면 세션 AI 도구 (예: Claude 설계 → Codex 구현 → Gemini 리뷰) */
        public String agent = "";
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
        /** 비우면 각 도구의 기본 모델 */
        public String model = "";
        /** worktree를 처음 만들 때 새 브랜치를 딸 곳. 비우면 원래 폴더의 지금 HEAD */
        public String baseBranch = "";
        /** 이 세션이 맡은 GitHub Issue (0이면 없음). PR 본문에 Closes #번호로 이어 준다 */
        public int issueNumber;
        public String issueUrl = "";
        public List<Step> steps = new ArrayList<Step>();
        /** 제목을 사람이 안 적어 본문 첫 줄로 임시로 둔 상태. AI가 KIT-TITLE 로 정해 주거나 사람이 고치면 false */
        public boolean titleAuto;
    }

    public static final class State {
        public String status = "idle";
        /** AI가 답 끝에 KIT-ASK 로 남긴 질문. 있으면 승인 대기로 멈춘다 */
        public String askText;
        /** 질문이 자유 지시(대화) 실행에서 나왔는지. 그렇다면 승인·답은 대화로 이어 간다 */
        public boolean askChat;
        /** 질문이 "막힌 명령을 허용할까요?"인지. 예면 막힌 명령을 모두 허용하고 이어 간다 */
        public boolean askPerm;
        /** 사용량 한도에 걸려 멈춘 답 (예: "resets 1:20pm"). 있으면 보드에 "한도 대기"로 두고, 다음 실행에서 지운다 */
        public String limit;
        /** 사람이 마지막 결과를 확인했는지. 실행이 끝나면 false (화면의 "검토 필요") */
        public boolean reviewed = true;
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
        /** 사람이 "허용하고 다시"로 연 명령 규칙. 설정(Config)이 아니라 상태에 둬서 내보내기·가져오기로 남에게 넘어가지 않는다 */
        public List<String> allow = new ArrayList<String>();
        /** 마지막 실행의 한 줄 요약 (바꾼 파일·테스트·비용·막힌 작업·허용할 수 있는 명령) */
        public Map<String, Object> summary;
        /** 세션 도구가 아닌 단계 도구의 대화 id (도구마다 대화가 따로다) */
        public Map<String, String> toolSessions = new LinkedHashMap<String, String>();
        /** 단계마다 AI가 남긴 마지막 답 (앞부분). 다른 도구로 넘어갈 때 앞 단계 결과로 넘긴다 */
        public List<String> stepNotes = new ArrayList<String>();
        /** worktree 단계 체크포인트: {step, commit, at}. step 0은 worktree를 만든 시점 */
        public List<Map<String, Object>> checkpoints = new ArrayList<Map<String, Object>>();
        /** 끝난 단계마다 걸린 시간(ms), 최근 것부터 최대 30개. 화면이 남은 시간을 어림한다 */
        public List<Long> stepMs = new ArrayList<Long>();
        /** 사용량·연결 문제로 실패했을 때 자동으로 다시 할 시각(ms)과 횟수 */
        public Long retryAt;
        public int retries;
        /** PR 대상 브랜치: worktree를 딴 기준 브랜치, 없으면 그때 원래 폴더의 브랜치 */
        public String prBase;
        public String prUrl;
        /** 보관한 시각. 있으면 보드에서 숨기고 세션 개수 제한에서 뺀다 (기록·대화 id는 그대로 둔다) */
        public String archivedAt;
        /** PC 간 동기화: 마지막으로 올리거나 받아 적용한 태스크 시각(ms) */
        public long syncAt;
        /** 다른 PC가 마지막으로 올린 상태 (내가 다시 올리면 지운다) */
        public String remoteDevice;
        public String remoteDeviceId;
        public String remoteStatus;
        public long remoteAt;
        /** 다른 PC에서 만든 태스크면 그 PC 이름 */
        public String fromDevice;
        /** 다른 PC의 대화를 받아 와서, 다음 지시는 인계 글과 함께 새 대화로 시작한다 */
        public boolean handoff;
        public List<Map<String, Object>> events = new ArrayList<Map<String, Object>>();
    }

    /** 확인이 필요한 시작 (승인 없이 끝까지 + 파일 수정 허용) */
    public static final class NeedsConfirm extends IllegalArgumentException {
        NeedsConfirm(String m) {
            super(m);
        }
    }

    static final int MAX_SESSIONS = 30;
    static final int MAX_RUNNING = 4;
    static final int MAX_EVENTS = 1500;

    private static final class Session {
        Config config;
        final State state;
        volatile String runId;
        volatile boolean stopRequested;
        boolean autoResumed;   // 모두 허용이라 묻지 않고 한 번 이어 갔다 (같은 일로 계속 도는 것을 막는다)
        String runKind;
        int runStep;
        int runFrom;
        long runStartMs;
        String runTool;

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
    /** 내 다른 PC와 태스크 맞추기. 시험에서는 직접 넣는다 */
    TaskSync sync;
    /** 프로젝트를 고르지 않은 태스크가 일하는 폴더 (~/.kit/general) */
    Path generalDir;

    private Path kitDir;   // 도구별 기본 권한(agent-perms.json). 시험용 생성자에서는 null → 기본값

    public WorkspaceRunner(KitEnv env) {
        this(new WorkspaceStore(env.kitDir().resolve("workspace")), chatAgent(env));
        attachDir = env.kitDir().resolve("attachments");
        for (Path d : new Path[]{env.teamRepoDir().resolve("workspace-templates"), env.teamRepoDir().resolve("kit").resolve("workspace-templates"),
                env.repoDir().resolve("kit").resolve("workspace-templates")}) {
            if (!teamTemplateDirs.contains(d)) {
                teamTemplateDirs.add(d);
            }
        }
        generalDir = env.kitDir().resolve("general");
        kitDir = env.kitDir();
        sync = TaskSync.forEnv(env);
        sync.start(this::syncPull);
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(20_000);
                    tickRetries(System.currentTimeMillis());
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException ignored) {
                    // 다음 주기에 다시
                }
            }
        }, "kit-ws-retry");
        t.setDaemon(true);
        t.start();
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
                recoverLimit(s);
                sessions.put(id, s);
            } catch (IOException ignored) {
                // 깨진 세션 파일은 건너뛴다
            }
        }
    }

    static Agent chatAgent(final KitEnv env) {
        return new Agent() {
            public String start(String tool, String dir, String prompt, String sessionId, String permission, List<String> allow, String model) throws IOException {
                return new ChatRunner(env).sendWith(tool, dir, prompt, sessionId, permission, allow, model, true);
            }

            public List<String> answer(String runId, String req, String decision) {
                return ChatRunner.answer(runId, req, decision);
            }

            public void allowAll(String runId, boolean on) {
                ChatRunner.allowAll(runId, on);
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
        v.put("summary", s.state.summary);
        v.put("allow", s.state.allow);
        v.put("checkpoints", s.state.checkpoints);
        v.put("retryAt", s.state.retryAt);
        v.put("stepMs", s.state.stepMs);
        v.put("askText", s.state.askText);
        v.put("askPerm", s.state.askPerm);
        v.put("limit", s.state.limit);
        v.put("permWait", permWait(s));
        v.put("reviewed", s.state.reviewed);
        v.put("archivedAt", s.state.archivedAt);
        v.put("runStart", "running".equals(s.state.status) && s.runStartMs > 0 ? s.runStartMs : null);
        if (s.state.remoteDevice != null || s.state.fromDevice != null) {
            Map<String, Object> r = new LinkedHashMap<String, Object>();
            r.put("device", s.state.remoteDevice);
            r.put("status", s.state.remoteStatus);
            r.put("at", s.state.remoteAt > 0 ? s.state.remoteAt : null);
            r.put("busy", remoteBusy(s));
            r.put("from", s.state.fromDevice);
            v.put("remote", r);
        }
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
            case "failed":
                if (s.state.retryAt != null) {
                    return "자동 재개 예정 " + new SimpleDateFormat("HH:mm").format(new Date(s.state.retryAt)) + (d < st.size() ? " · " + st.get(d).title : "");
                }
                return d < st.size() ? "다음 · " + st.get(d).title : "";
            default:
                return d < st.size() ? "다음 · " + st.get(d).title : "";
        }
    }

    // ---- 만들기·설정 ----

    /** 보관하지 않은 세션 수. 개수 제한은 이것만 센다 */
    int liveCount() {
        int n = 0;
        for (Session s : sessions.values()) {
            if (s.state.archivedAt == null) {
                n++;
            }
        }
        return n;
    }

    static final String FREE_HINT = "끝난 태스크를 보관하거나 지우면 자리가 생겨요 (보관함은 세지 않아요)";

    String fullMessage() {
        return "보드의 태스크가 " + MAX_SESSIONS + "개라 더 만들 수 없어요. " + FREE_HINT;
    }

    public Map<String, Object> create(String workingDirectory) throws IOException {
        if (liveCount() >= MAX_SESSIONS) {
            throw new IllegalArgumentException(fullMessage());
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
                    || !c.branch.equals(s.config.branch) || !c.baseBranch.equals(s.config.baseBranch))) {
                throw new IllegalArgumentException("이 세션은 이미 worktree(" + s.state.wtBranch + ")에서 일하고 있어요. 작업 방식·폴더·브랜치를 바꾸려면 먼저 worktree를 정리하세요");
            }
            if (s.config.titleAuto && !c.task.equals(s.config.task)) {   // ⚙ 설정에서 제목을 고쳤다
                c.titleAuto = false;
            }
            boolean planChanged = !plan(c).equals(plan(s.config));
            if (!c.agent.equals(s.config.agent) && s.state.sessionId != null) {   // 대화 기록은 도구마다 따로라 이어지지 않는다
                s.state.sessionId = null;
                s.state.toolSessions.clear();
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
        if (liveCount() + n > MAX_SESSIONS) {
            throw new IllegalArgumentException("보드의 태스크는 " + MAX_SESSIONS + "개까지예요. 지금 " + liveCount() + "개라 " + n + "개를 더 만들 수 없어요. " + FREE_HINT);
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

    /** 보드에서 숨긴다. 대화 기록·대화 id·브랜치는 남기고, cleanWorktree면 작업 폴더만 정리한다 (커밋 안 한 변경이 있으면 멈춤) */
    public Map<String, Object> archive(String id, boolean cleanWorktree) throws IOException {
        Session s = get(id);
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("실행 중에는 보관할 수 없어요. 먼저 중단하세요");
            }
            if (s.state.archivedAt != null) {
                return view(s);
            }
            if (cleanWorktree && s.state.worktree != null) {
                String branch = s.state.wtBranch;
                removeWorktree(s);
                log(s, "info", "worktree를 정리했어요. 브랜치 " + branch + "는 저장소에 남겨 뒀어요.");
            }
            s.state.retryAt = null;
            s.state.archivedAt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss").format(new Date());
            log(s, "info", "보관했어요. 보관함에서 꺼내면 이어서 할 수 있어요.");
            persist(s);
            return view(s);
        }
    }

    public Map<String, Object> unarchive(String id) {
        Session s = get(id);
        synchronized (s) {
            if (s.state.archivedAt == null) {
                return view(s);
            }
            if (liveCount() >= MAX_SESSIONS) {
                throw new IllegalArgumentException("보드의 세션이 " + MAX_SESSIONS + "개라 꺼낼 수 없어요. 다른 태스크를 보관하거나 지운 뒤 꺼내세요");
            }
            s.state.archivedAt = null;
            log(s, "info", "보관함에서 꺼냈어요.");
            persist(s);
            return view(s);
        }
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
            if (sync != null) {   // 다른 PC에는 지웠다고 알린다 (그쪽 기록은 보관함으로)
                TaskSync.Rec r = record(s);
                r.deleted = true;
                sync.offer(s.config.workingDirectory, r);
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
        c.titleAuto = in.titleAuto;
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
        if (!c.permission.matches(ChatRunner.MODES)) {
            throw new IllegalArgumentException("권한은 read, edit, test, all 중 하나예요");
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
        c.model = ChatRunner.checkModel(in.model);
        c.baseBranch = "worktree".equals(c.isolation) ? trim(in.baseBranch, 120, "기준 브랜치") : "";
        if (!c.baseBranch.isEmpty() && (!c.baseBranch.matches("[A-Za-z0-9._/-]{1,120}") || c.baseBranch.startsWith("-"))) {
            throw new IllegalArgumentException("기준 브랜치 이름에는 영문·숫자·. _ / - 만 쓸 수 있어요");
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
            x.permission = st.permission == null ? "" : st.permission;
            if (!x.permission.matches("|" + ChatRunner.MODES)) {
                throw new IllegalArgumentException("단계 권한은 read, edit, test, all 중 하나예요");
            }
            x.agent = st.agent == null || st.agent.equals(c.agent) ? "" : st.agent;
            if (!x.agent.isEmpty() && !AgentEvents.TOOLS.contains(x.agent)) {
                throw new IllegalArgumentException("단계 AI 도구는 claude, codex, gemini 중 하나예요");
            }
            c.steps.add(x);
        }
        return c;
    }

    private static String plan(Config c) {
        StringBuilder sb = new StringBuilder(c.workingDirectory + "|" + c.permission + "|" + c.approvalMode + "|" + c.isolation + "|" + c.agent);
        sb.append('|').append(c.baseBranch);
        for (Step s : c.steps) {
            sb.append('|').append(s.title).append(s.requiresApproval ? "*" : "").append('/').append(s.permission).append('/').append(s.agent);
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
            s.state.retryAt = null;
            if ("none".equals(s.config.approvalMode) && writes(s.config) && !confirmed) {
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

    /** 세션이나 어느 단계라도 파일 수정 이상을 허용하는지 */
    static boolean writes(Config c) {
        for (Step st : c.steps) {
            if (!"read".equals(st.permission.isEmpty() ? c.permission : st.permission)) {
                return true;
            }
        }
        return c.steps.isEmpty() && !"read".equals(c.permission);
    }

    static String stepTool(Config c, int index) {
        return index >= 0 && index < c.steps.size() && !c.steps.get(index).agent.isEmpty() ? c.steps.get(index).agent : c.agent;
    }

    static String stepPermission(Config c, int index) {
        return index >= 0 && index < c.steps.size() && !c.steps.get(index).permission.isEmpty() ? c.steps.get(index).permission : c.permission;
    }

    private String sessionFor(Session s, String tool) {
        return tool.equals(s.config.agent) ? s.state.sessionId : s.state.toolSessions.get(tool);
    }

    private static void resetSessions(Session s) {
        s.state.sessionId = null;
        s.state.toolSessions.clear();
    }

    public Map<String, Object> approve(String id) {
        Session s = get(id);
        synchronized (s) {
            if (!"waiting".equals(s.state.status)) {
                throw new IllegalArgumentException("승인을 기다리는 단계가 없어요");
            }
            if (s.state.askChat) {   // 대화 중 AI가 물은 것: 그대로 진행하라고 대화로 답한다
                ensureSlot(s);
                chat(s, "그대로 진행해 주세요.");
                return view(s);
            }
            s.state.askText = null;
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
            if (s.state.askChat) {
                chat(s, m);
                return view(s);
            }
            s.state.askText = null;
            log(s, "me", m);
            s.state.done = Math.max(0, s.state.done - 1);
            runStep(s, s.state.done, m);
            return view(s);
        }
    }

    /** 입력창의 모델 선택. 다음 실행부터 쓴다 (일하는 중인 실행은 그대로) */
    public Map<String, Object> setModel(String id, String model) {
        Session s = get(id);
        String m = ChatRunner.checkModel(model);
        synchronized (s) {
            if (!m.equals(s.config.model)) {
                s.config.model = m;
                log(s, "info", "모델을 " + (m.isEmpty() ? "기본 모델" : m) + "(으)로 바꿨어요. 다음 실행부터 써요.");
                persist(s);
            }
            return view(s);
        }
    }

    /** 권한 모드 (Claude Code처럼 입력창에서 바꾼다). 실행 중이면 "모두 허용"은 바로, 나머지는 다음 실행부터 */
    public Map<String, Object> setPermission(String id, String mode) {
        Session s = get(id);
        String m = mode == null ? "" : mode.trim();
        if (!m.matches(ChatRunner.MODES)) {
            throw new IllegalArgumentException("권한은 read, edit, test, all 중 하나예요");
        }
        synchronized (s) {
            if (!m.equals(s.config.permission)) {
                s.config.permission = m;
                boolean live = "running".equals(s.state.status) && s.runId != null;
                if (live) {
                    agent.allowAll(s.runId, "all".equals(m));
                }
                log(s, "info", "권한을 '" + ChatRunner.label(m) + "'(으)로 바꿨어요" + (live && !"all".equals(m) ? ". 다음 실행부터 써요." : "."));
                persist(s);
            }
            return view(s);
        }
    }

    /** 실행 중 권한 질문에 답한다. always면 그 명령을 이 태스크에서 다시 묻지 않는다 */
    public Map<String, Object> permit(String id, String req, String decision) {
        Session s = get(id);
        if (decision == null || !decision.matches("allow|always|deny")) {
            throw new IllegalArgumentException("답은 allow, always, deny 중 하나예요");
        }
        synchronized (s) {
            if (!"running".equals(s.state.status) || s.runId == null) {
                throw new IllegalArgumentException("이미 끝난 실행이에요");
            }
            List<String> keep = agent.answer(s.runId, req == null ? "" : req, decision);
            for (String r : keep) {
                if (ChatRunner.isAllowRule(r) && !s.state.allow.contains(r) && s.state.allow.size() < 100) {
                    s.state.allow.add(r);
                }
            }
            persist(s);
            return view(s);
        }
    }

    /** 이번 실행에서 아직 답하지 않은 권한 질문 (화면이 카드·보드에 띄운다). 없으면 null */
    private static Map<String, Object> permWait(Session s) {
        if (!"running".equals(s.state.status)) {
            return null;
        }
        int from = Math.max(0, Math.min(s.runFrom - s.state.dropped, s.state.events.size()));
        Map<String, Object> open = null;
        java.util.Set<Object> answered = new java.util.HashSet<Object>();
        List<Map<String, Object>> evs = s.state.events.subList(from, s.state.events.size());
        for (int i = evs.size() - 1; i >= 0; i--) {
            Map<String, Object> e = evs.get(i);
            if ("permdone".equals(e.get("kind"))) {
                answered.add(e.get("req"));
            } else if ("perm".equals(e.get("kind")) && !answered.contains(e.get("req"))) {
                open = e;
            }
        }
        return open;
    }

    /** 자유 지시. 승인 대기 중이면 수정 요청으로 다룬다 */
    public Map<String, Object> send(String id, String message) {
        return send(id, message, null);
    }

    /** images: 화면에서 붙여 넣은 이미지(data URL)의 JSON 배열. 파일로 저장하고 AI가 Read로 열도록 경로를 지시 끝에 붙인다 */
    public Map<String, Object> send(String id, String message, String images) {
        Session s = get(id);
        String m = trim(message, 4000, "지시");
        List<byte[]> imgs = parseImages(images);
        if (m.isEmpty() && !imgs.isEmpty()) {
            m = "붙인 이미지를 봐 주세요";
        }
        if (m.isEmpty()) {
            throw new IllegalArgumentException("지시가 비어 있어요");
        }
        synchronized (s) {
            s.autoResumed = false;   // 사람이 새로 시켰으면 모두 허용 자동 이어 가기를 다시 쓸 수 있다
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("AI가 일하는 중이에요. 중단한 뒤 지시하세요");
            }
            guardRemote(s);
            if (!imgs.isEmpty()) {
                m = m + attachNote(saveImages(s.config.id, imgs));
            }
            if ("waiting".equals(s.state.status)) {
                return revise(id, m);
            }
            ensureSlot(s);
            // 단계 없는 대화가 실패로 남았으면 다음 지시가 잘 끝났을 때 실패 표시를 걷는다
            s.state.resumeStatus = "failed".equals(s.state.status) && s.config.steps.isEmpty() ? "idle" : s.state.status;
            chat(s, m);
            return view(s);
        }
    }

    static final int MAX_IMAGES = 5;
    static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    static final String ATTACH_HEAD = "[첨부 이미지]";
    private static final Pattern DATA_URL = Pattern.compile("^data:image/(png|jpeg|gif|webp);base64,([A-Za-z0-9+/=]+)$");
    /** 붙여 넣은 이미지를 둘 곳. 비면(테스트) 임시 폴더 */
    Path attachDir;

    static List<byte[]> parseImages(String json) {
        List<byte[]> out = new ArrayList<byte[]>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        com.fasterxml.jackson.databind.JsonNode arr;
        try {
            arr = WorkspaceStore.JSON.readTree(json);
        } catch (IOException e) {
            throw new IllegalArgumentException("이미지를 읽지 못했어요");
        }
        if (arr == null || !arr.isArray()) {
            throw new IllegalArgumentException("이미지를 읽지 못했어요");
        }
        if (arr.size() > MAX_IMAGES) {
            throw new IllegalArgumentException("이미지는 한 번에 " + MAX_IMAGES + "장까지예요");
        }
        for (com.fasterxml.jackson.databind.JsonNode n : arr) {
            java.util.regex.Matcher mt = DATA_URL.matcher(n.asText(""));
            if (!mt.matches()) {
                throw new IllegalArgumentException("PNG·JPEG·GIF·WebP 이미지만 붙일 수 있어요");
            }
            byte[] b;
            try {
                b = java.util.Base64.getDecoder().decode(mt.group(2));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("이미지를 읽지 못했어요");
            }
            if (b.length > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException("이미지 한 장은 5MB까지예요");
            }
            out.add(b);
        }
        return out;
    }

    /** 확장자는 내용(매직 바이트)으로 정한다: data URL의 형식 표기는 화면이 보낸 값이라 믿지 않는다 */
    static String imageExt(byte[] b) {
        if (b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "png";
        }
        if (b.length > 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8) {
            return "jpg";
        }
        if (b.length > 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return "gif";
        }
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "webp";
        }
        throw new IllegalArgumentException("PNG·JPEG·GIF·WebP 이미지만 붙일 수 있어요");
    }

    private List<Path> saveImages(String sessionId, List<byte[]> imgs) {
        List<Path> out = new ArrayList<Path>();
        try {
            Path base = attachDir != null ? attachDir : Paths.get(System.getProperty("java.io.tmpdir"), "kit-attachments");
            Path dir = base.resolve(sessionId.replaceAll("[^A-Za-z0-9_-]", "_"));
            Files.createDirectories(dir);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
            for (int i = 0; i < imgs.size(); i++) {
                byte[] b = imgs.get(i);
                Path f = dir.resolve(stamp + "-" + rand(3) + "." + imageExt(b));
                Files.write(f, b);
                out.add(f.toAbsolutePath());
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("이미지를 저장하지 못했어요: " + e.getMessage());
        }
        return out;
    }

    static String attachNote(List<Path> files) {
        StringBuilder sb = new StringBuilder("\n\n").append(ATTACH_HEAD).append(" 사람이 붙인 이미지예요. 답하기 전에 Read 도구로 열어 보세요");
        for (Path f : files) {
            sb.append("\n- ").append(f.toString().replace('\\', '/'));
        }
        return sb.toString();
    }

    /** 자유 지시를 같은 대화로 실행한다. 승인 대기(질문)에서 오면 끝난 뒤 대화 상태(idle)로 돌아간다 */
    private void chat(Session s, String m) {
        String pre = "";
        if (s.state.handoff) {   // 다른 PC에서 한 대화는 이 PC의 AI 대화에 없다: 요약해서 새 대화로
            pre = cut(handoff(s, OTHER_PC_HEAD), Math.max(1000, HANDOFF_MAX - m.length())) + "\n\n## 이번 지시\n";
            s.state.handoff = false;
            s.state.sessionId = null;
            s.state.toolSessions.clear();
        }
        log(s, "me", m);
        if ("waiting".equals(s.state.status)) {
            s.state.resumeStatus = s.config.steps.isEmpty() || s.state.done >= s.config.steps.size() ? "idle" : "ready";
        }
        s.state.askText = null;
        s.state.askChat = false;
        s.state.askPerm = false;
        s.runKind = "chat";
        s.runStep = -1;
        launch(s, pre + m + "\n\n" + ASK_RULE);
    }

    static final String NEED_RULE = "명령은 괄호 ( )로 묶지 말고 하나씩 실행하세요(묶으면 허용된 명령이어도 권한 검사에 막혀요). "
            + "권한에 막혀 못 한 일이 있으면 무엇이 막혔는지 늘어놓지 말고, 답의 마지막 줄에 `KIT-NEED: 무엇을 하려는지 한 구절`"
            + "(예: KIT-NEED: 테스트를 돌려 고친 것을 확인하려면)을 쓰세요. 화면이 사람에게 허용할지 물어봐요.";

    /** 화면이 사람에게 누르기만 하면 되는 답 버튼을 보여 준다 (질문이면 고를 답, 끝났으면 이어서 시킬 말) */
    static final String REPLY_RULE = "고를 만한 답이 있으면 질문 뒤에 ` | `로 2~3개 붙이세요(예: `KIT-ASK: 재고 복구를 언제 할까요? | 결제 실패 즉시 | 5분마다 배치로`). "
            + "멈추지 않고 끝냈으면 마지막 줄에 사람이 이어서 시킬 만한 짧은 말 2~3개를 `KIT-NEXT: 테스트도 추가해줘 | 커밋 메시지 써줘`처럼 쓰세요(없으면 생략).";

    /** 화면이 답을 문서처럼 보여 주므로, 훑어 읽기 좋게 쓰게 한다 */
    static final String FORMAT_RULE = "답은 결론을 한두 문장으로 먼저 쓰고, 핵심 결론·숫자·파일 이름은 **굵게**, 나머지는 짧은 목록으로 쓰세요.";

    static final String ASK_RULE = "[팀 AI 키트] 끝까지 스스로 진행하세요. 사람이 정해야만 하는 것(되돌리기 어려운 변경, 요구가 모호한 선택)이 있을 때만 멈추고, "
            + "답의 마지막 줄에 `KIT-ASK: 질문 한 문장`을 쓰세요. " + REPLY_RULE + " " + FORMAT_RULE + " "
            + NEED_RULE;

    /** Claude는 허용 목록 밖의 도구를 쓰면 화면이 그 자리에서 사람에게 묻는다 */
    static final String CLAUDE_PERM_RULE = "명령은 괄호 ( )로 묶지 말고 하나씩 실행하세요. 권한이 필요한 명령도 그냥 실행하세요: "
            + "화면이 그 자리에서 사람에게 허용할지 묻고, 허용하면 그대로 이어져요. 거절되면 다른 방법을 찾거나 왜 필요한지 짧게 말하세요.";

    /** 태스크: 제목·설명만으로 세션을 만들고 바로 시작한다. 단계는 나누지 않고 AI가 한 대화로 끝까지 하고, 필요하면 묻는다 */
    public Map<String, Object> task(String dir, String title, String goal, String agentName) throws IOException {
        return task(dir, title, goal, agentName, "");
    }

    /** model: 비우면 AI 설정의 기본 모델, 그것도 없으면 도구 자체의 기본 모델 */
    public Map<String, Object> task(String dir, String title, String goal, String agentName, String model) throws IOException {
        String t = title == null ? "" : title.trim(), g = goal == null ? "" : goal.trim();
        if (t.isEmpty() && g.isEmpty()) {
            throw new IllegalArgumentException("할 일을 적어 주세요");
        }
        if ((dir == null || dir.trim().isEmpty()) && generalDir != null) {
            Files.createDirectories(generalDir);
            dir = generalDir.toString();
        }
        Map<String, Object> v = create(dir);
        String id = ((Config) v.get("config")).id;
        Config c = new Config();
        c.task = t.isEmpty() ? draftTitle(g) : t;
        c.titleAuto = t.isEmpty();
        c.goal = g;
        c.agent = agentName == null || agentName.isEmpty() ? "claude" : agentName;
        c.workingDirectory = ((Config) v.get("config")).workingDirectory;
        c.permission = AgentPerms.of(kitDir, c.agent);
        c.approvalMode = "none";
        c.model = model == null ? "" : model;
        try {
            save(id, c);
        } catch (IllegalArgumentException e) {
            delete(id);
            throw e;
        }
        return startTask(id);
    }

    /** 아직 시작하지 않은 태스크를 시작한다. 동시 실행 자리가 없으면 시작 전으로 남기고 알린다 */
    public Map<String, Object> startTask(String id) {
        Session s = get(id);
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("이미 실행 중이에요");
            }
            if (s.state.archivedAt != null) {
                throw new IllegalArgumentException("보관한 태스크예요. 보관함에서 꺼낸 뒤 시작하세요");
            }
            guardRemote(s);
            try {
                ensureSlot(s);
            } catch (IllegalArgumentException e) {
                log(s, "info", "동시 실행 자리가 없어 아직 시작하지 않았어요. 다른 태스크가 끝나면 ▶ 시작을 누르세요.");
                persist(s);
                return view(s);
            }
            Config c = s.config;
            log(s, "me", c.goal.isEmpty() ? c.task : c.goal);
            s.state.resumeStatus = "idle";
            s.state.askText = null;
            s.state.askChat = false;
            s.runKind = "chat";
            s.runStep = -1;
            launch(s, taskPrompt(c));
            return view(s);
        }
    }

    /** 본문만 적은 태스크의 임시 제목: 첫 줄에서 마크다운 기호를 빼고 40자까지 */
    static String draftTitle(String goal) {
        for (String l : (goal == null ? "" : goal).split("\\R")) {
            String t = l.replaceAll("^\\s*(?:[#>*•-]+|\\d+[.)])\\s*", "").replaceAll("[`*_]", "").trim();
            if (!t.isEmpty()) {
                return t.length() > 40 ? t.substring(0, 39).trim() + "…" : t;
            }
        }
        return "새 태스크";
    }

    static final String TITLE_RULE = "이 태스크에는 아직 제목이 없어요. 답 끝에 따로 한 줄로 `KIT-TITLE: 할 일의 핵심을 담은 제목`"
            + "(25자 안팎, 명사형, 예: KIT-TITLE: 최신순 정렬 시간 누락 수정)을 쓰세요. 화면이 그 줄을 태스크 제목으로 써요.";

    private static final Pattern TITLE_LINE = Pattern.compile("(?m)^\\s*`?KIT-TITLE:\\s*(.+?)`?\\s*$");

    /** AI 답의 KIT-TITLE 제목 (마지막 것). 없으면 null */
    static String titleOf(Map<String, Object> result) {
        if (result == null || result.get("text") == null) {
            return null;
        }
        java.util.regex.Matcher m = TITLE_LINE.matcher(String.valueOf(result.get("text")));
        String t = null;
        while (m.find()) {
            t = m.group(1).replaceAll("[`*_\"]", "").trim();
        }
        return t == null || t.isEmpty() ? null : (t.length() > 100 ? t.substring(0, 100).trim() : t);
    }

    /** 사람이 제목을 고친다. 고친 뒤에는 AI 제목으로 덮어쓰지 않는다 (실행 중에도 된다) */
    public Map<String, Object> rename(String id, String title) {
        Session s = get(id);
        String t = trim(title, 100, "제목");
        if (t.isEmpty()) {
            throw new IllegalArgumentException("제목을 적어 주세요");
        }
        synchronized (s) {
            s.config.task = t;
            s.config.titleAuto = false;
            persist(s);
            return view(s);
        }
    }

    static String taskPrompt(Config c) {
        // 첫 줄이 AI 도구의 대화 제목이 된다
        StringBuilder p = new StringBuilder(c.task + "\n[팀 AI 키트 · 태스크]\n");
        if (!c.goal.isEmpty()) {
            p.append(c.goal).append('\n');
        }
        if (c.issueNumber > 0) {
            p.append("맡은 GitHub Issue: #").append(c.issueNumber).append(c.issueUrl.isEmpty() ? "" : " " + c.issueUrl).append('\n');
        }
        p.append("\n질문이면 평소 대화처럼 답만 하세요. 파일을 고쳤거나 명령을 돌렸으면 끝에 한 일과 결과(바꾼 파일, 확인한 것, 남은 문제)를 짧게 정리하세요. 커밋·푸시는 하지 마세요.\n").append(ASK_RULE);
        if (c.titleAuto) {
            p.append('\n').append(TITLE_RULE);
        }
        return p.toString();
    }

    /** 사람이 결과를 확인했다 (화면의 "확인 완료") */
    public Map<String, Object> reviewed(String id) {
        return reviewed(id, false);
    }

    /** quiet: 태스크를 열어 답을 읽은 것으로 확인 (대화에 줄을 남기지 않는다) */
    public Map<String, Object> reviewed(String id, boolean quiet) {
        Session s = get(id);
        synchronized (s) {
            if (quiet && s.state.reviewed) {
                return view(s);
            }
            s.state.reviewed = true;
            if (!quiet) {
                log(s, "info", "결과를 확인했어요.");
            }
            persist(s);
            return view(s);
        }
    }

    private void askHuman(Session s, String ask, boolean fromChat) {
        s.state.status = "waiting";
        s.state.askText = ask;
        s.state.askChat = fromChat;
        s.state.askPerm = false;
        log(s, "ask", ask);
    }

    private static final Pattern NEED_LINE = Pattern.compile("(?m)^\\s*`?KIT-NEED:\\s*(.+?)`?\\s*$");

    /** AI가 KIT-NEED 로 남긴 "무엇을 하려는지" (마지막 것). 없으면 null */
    static String needOf(Map<String, Object> result) {
        if (result == null || result.get("text") == null) {
            return null;
        }
        java.util.regex.Matcher m = NEED_LINE.matcher(String.valueOf(result.get("text")));
        String q = null;
        while (m.find()) {
            q = m.group(1).trim();
        }
        return q == null || q.isEmpty() ? null : cut(q, 200);
    }

    /** 사람에게 물을 한 문장: 무엇이 막혔는지가 아니라 무엇을 하려고 권한이 필요한지 */
    static String permQuestion(String need, int count) {
        String n = need == null ? "" : need.replaceAll("[.。\\s]+$", "").replaceAll("\\s*권한이 필요(해요|합니다)?$", "");
        return (n.isEmpty() ? "작업을 이어 가려면 명령 " + count + "개를 실행할" : n) + " 권한이 필요해요. 승인할까요?";
    }

    /** 마지막 요약이 제안한 허용 규칙 중 아직 열지 않은 것 (Claude만: 다른 도구는 명령 단위 허용이 없다) */
    private static List<String> rulesLeft(Session s) {
        List<String> out = new ArrayList<String>();
        Object rules = s.state.summary == null ? null : s.state.summary.get("rules");
        if (!(rules instanceof List) || !"claude".equals(s.config.agent)) {
            return out;
        }
        for (Object r : (List<?>) rules) {
            String rule = String.valueOf(r);
            if (ChatRunner.isAllowRule(rule) && !s.state.allow.contains(rule) && !out.contains(rule)) {
                out.add(rule);
            }
        }
        return out;
    }

    private static final Pattern ASK_LINE = Pattern.compile("(?m)^\\s*`?KIT-ASK:\\s*(.+?)`?\\s*$");

    /** AI 답의 KIT-ASK 질문 (마지막 것). 없으면 null */
    static String askOf(Map<String, Object> result) {
        if (result == null || result.get("text") == null) {
            return null;
        }
        java.util.regex.Matcher m = ASK_LINE.matcher(String.valueOf(result.get("text")));
        String q = null;
        while (m.find()) {
            q = m.group(1).split("\\s+\\|\\s+")[0].trim();
        }
        return q == null || q.isEmpty() ? null : cut(q, 500);
    }

    private static final Pattern NEXT_LINE = Pattern.compile("(?m)^\\s*`?KIT-NEXT:\\s*(.+?)`?\\s*$");

    /** 누르기만 하면 되는 답: KIT-ASK 의 " | " 뒤 답들, 질문이 없으면 KIT-NEXT 의 이어서 시킬 말. 최대 3개 */
    static List<String> repliesOf(Map<String, Object> result) {
        List<String> out = new ArrayList<String>();
        if (result == null || result.get("text") == null) {
            return out;
        }
        String text = String.valueOf(result.get("text")), line = null;
        java.util.regex.Matcher m = ASK_LINE.matcher(text);
        while (m.find()) {
            line = m.group(1);
        }
        String[] parts = line == null ? new String[0] : line.split("\\s+\\|\\s+");
        if (parts.length > 1) {
            parts = java.util.Arrays.copyOfRange(parts, 1, parts.length);
        } else if (line == null) {
            m = NEXT_LINE.matcher(text);
            String next = null;
            while (m.find()) {
                next = m.group(1);
            }
            parts = next == null ? new String[0] : next.split("\\s*\\|\\s*");
        } else {
            parts = new String[0];
        }
        for (String p : parts) {
            String r = p.trim().replaceAll("^`|`$", "");
            if (!r.isEmpty() && out.size() < 3) {
                out.add(cut(r, 80));
            }
        }
        return out;
    }

    /** 화면 스레드에 보일 AI의 답 (질문 줄은 뺀다) */
    static String answerOf(Map<String, Object> result) {
        if (result == null || result.get("text") == null) {
            return "";
        }
        String t = NEXT_LINE.matcher(TITLE_LINE.matcher(NEED_LINE.matcher(ASK_LINE.matcher(String.valueOf(result.get("text"))).replaceAll("")).replaceAll("")).replaceAll("")).replaceAll("");
        return cut(t.trim(), 20000);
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
        String tool = stepTool(s.config, index);
        log(s, "step", "단계 " + (index + 1) + " 시작: " + st.title + (tool.equals(s.config.agent) ? "" : " · " + AgentEvents.name(tool)));
        String prior = sessionFor(s, tool) == null ? priorNotes(s, index) : null;
        launch(s, stepPrompt(s.config, index, feedback, prior));
    }

    private void launch(final Session s, String prompt) {
        s.stopRequested = false;
        s.state.limit = null;
        s.state.status = "running";
        s.runFrom = s.state.dropped + s.state.events.size();
        s.runStartMs = System.currentTimeMillis();
        boolean step = "step".equals(s.runKind);
        s.runTool = step ? stepTool(s.config, s.runStep) : s.config.agent;
        String perm = step ? stepPermission(s.config, s.runStep) : s.config.permission;
        active.add(s.config.id);
        try {
            String dir = runDir(s);
            if ("claude".equals(s.runTool)) {
                prompt = prompt.replace(NEED_RULE, CLAUDE_PERM_RULE);   // Claude는 실행 중에 바로 묻는다
            }
            s.runId = agent.start(s.runTool, dir, prompt, sessionFor(s, s.runTool), perm, new ArrayList<String>(s.state.allow), s.config.model);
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
                    if (s.runTool == null || s.runTool.equals(s.config.agent)) {
                        s.state.sessionId = (String) r.get("sessionId");
                    } else {
                        s.state.toolSessions.put(s.runTool, (String) r.get("sessionId"));
                    }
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
        String title = s.config.titleAuto ? titleOf(result) : null;
        if (title != null) {
            s.config.task = title;
            s.config.titleAuto = false;
        }
        if (s.stopRequested) {
            s.stopRequested = false;
            s.state.status = "chat".equals(s.runKind) ? orIdle(s.state.resumeStatus) : "stopped";
            log(s, "info", "chat".equals(s.runKind) ? "지시를 중단했어요." : "단계 " + (s.runStep + 1) + "을 중단했어요. 재개하면 이 단계를 다시 실행해요.");
            persist(s);
            return;
        }
        Map<String, Object> cp = null;
        if (ok && "step".equals(s.runKind)) {
            cp = checkpoint(s, s.runStep);
            note(s, s.runStep, result);
            s.state.retries = 0;
        }
        Map<String, Object> sum = summarize(s, result, cp);
        if (!ok && "chat".equals(s.runKind) && result == null && ((List<?>) sum.get("files")).isEmpty()) {
            // 도구가 아예 뜨지 않았거나 답 없이 끝난 지시: 빈 답 카드와 '완료' 표시를 남기지 않는다
            log(s, "error", "지시를 끝내지 못했어요. 위 오류를 확인하고 다시 보내 주세요.");
            s.state.status = s.state.summary == null ? "failed" : orIdle(s.state.resumeStatus);
            persist(s);
            return;
        }
        s.state.summary = sum;
        String ask = ok ? askOf(result) : null;
        if (ok && "step".equals(s.runKind) && sum.get("ms") instanceof Number) {
            s.state.stepMs.add(0, ((Number) sum.get("ms")).longValue());
            while (s.state.stepMs.size() > 30) {
                s.state.stepMs.remove(s.state.stepMs.size() - 1);
            }
        }
        String limit = result != null && result.get("limit") != null ? String.valueOf(result.get("limit")) : null;
        if (limit != null) {
            add(s, sum);
            s.state.limit = cut(limit, 300);
            s.state.status = "chat".equals(s.runKind) ? orIdle(s.state.resumeStatus) : "failed";
            Long reset = limitResetAt(limit, System.currentTimeMillis());
            if (reset != null && s.state.retries < RETRY_MINUTES.length) {
                s.state.retries++;
                s.state.retryAt = reset + LIMIT_GRACE_MS;
                log(s, "limit", "⏳ AI 사용량 한도에 걸려 멈췄어요. " + limitWhen(limit) + new SimpleDateFormat("HH:mm").format(new Date(s.state.retryAt))
                        + "에 멈춘 곳부터 자동으로 이어 해요. 지금 하려면 [이어 하기]를 누르세요.");
            } else {
                s.state.retryAt = null;
                log(s, "limit", "⏳ AI 사용량 한도에 걸려 멈췄어요. " + limitWhen(limit) + "한도가 풀리면 [이어 하기]를 누르면 멈춘 곳부터 해요.");
                if (!"chat".equals(s.runKind)) {
                    scheduleRetry(s, result);   // 풀리는 시각을 모르면 10·30·60분 뒤에 다시
                }
            }
            persist(s);
            return;
        }
        if ("chat".equals(s.runKind)) {
            add(s, sum);
            List<String> left = rulesLeft(s);
            if (ask != null) {
                askHuman(s, ask, true);
            } else if (!left.isEmpty() && "all".equals(s.config.permission) && !s.autoResumed) {
                // 실행 중에 '모두 허용'으로 바꾸기 전에 막힌 명령이 남은 경우: 이미 다 허용했으니 묻지 않고 이어 간다
                s.autoResumed = true;
                resumeAllowed(s, left, "권한이 모두 허용이라 막혔던 명령을 허용하고 이어서 해요");
                return;
            } else if (!left.isEmpty()) {
                String q = permQuestion(needOf(result), left.size());
                askHuman(s, q, true);
                s.state.askPerm = true;
            } else {
                s.state.status = orIdle(s.state.resumeStatus);
                s.state.reviewed = !ok;
            }
            if (ok) {
                s.state.retries = 0;
            }
            persist(s);
            return;
        }
        add(s, sum);
        int index = s.runStep;
        if (!ok) {
            s.state.status = "failed";
            log(s, "error", "단계 " + (index + 1) + "이 끝나지 않았어요. 다시 실행하거나 지시를 보내 고칠 수 있어요.");
            scheduleRetry(s, result);
            persist(s);
            return;
        }
        s.state.done = index + 1;
        log(s, "stepdone", "단계 " + (index + 1) + " 완료: " + s.config.steps.get(index).title);
        Object denials = result == null ? null : result.get("denials");
        boolean denied = denials instanceof List && !((List<?>) denials).isEmpty();
        if (ask != null) {
            askHuman(s, ask, false);
            persist(s);
        } else if (gate(s.config, index) || denied) {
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

    private static final Pattern TEST_CMD = Pattern.compile(
            "(gradlew|\\bgradle\\b|\\bmvnw?\\b|\\b(npm|pnpm|yarn)( run)? test|\\bpytest\\b|\\bgo test\\b|\\bcargo test\\b|\\bdotnet test\\b|\\bjest\\b|\\bvitest\\b)");

    /**
     * 방금 끝난 실행을 한 줄로: 바꾼 파일, 테스트 명령 결과, 비용, 막힌 작업. 로그를 다 읽지 않아도 승인할지 정하게 한다.
     * 테스트 결과는 그 명령 바로 다음 로그가 오류(도구 실패)인지로만 본다 — 직접 증거가 아니라 "추정"으로 보여 준다
     */
    static Map<String, Object> summarize(List<Map<String, Object>> evs, Map<String, Object> result) {
        java.util.LinkedHashSet<String> files = new java.util.LinkedHashSet<String>();
        int tests = 0, blocked = 0;
        Boolean testOk = null;
        for (int i = 0; i < evs.size(); i++) {
            Map<String, Object> e = evs.get(i);
            String kind = String.valueOf(e.get("kind")), text = String.valueOf(e.get("text"));
            if (!"tool".equals(kind)) {
                continue;
            }
            if (text.startsWith("파일 수정: ")) {
                for (String f : text.substring(7).split(", ")) {
                    if (!f.trim().isEmpty()) {
                        files.add(f.trim());
                    }
                }
            } else if (text.startsWith("명령 실행: ") && TEST_CMD.matcher(text).find()) {
                Map<String, Object> n = i + 1 < evs.size() ? evs.get(i + 1) : null;
                String nk = n == null ? "" : String.valueOf(n.get("kind")), nt = n == null ? "" : String.valueOf(n.get("text"));
                if ("denied".equals(nk) && nt.startsWith("권한이 없어")) {   // 권한에 막혀 돌지 않은 테스트를 실패로 세지 않는다
                    blocked++;
                    continue;
                }
                tests++;
                testOk = !("denied".equals(nk) || "error".equals(nk) || ("tool".equals(nk) && nt.startsWith("명령 실패")));
            }
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("kind", "summary");
        List<String> names = new ArrayList<String>();
        for (String f : files) {
            String b = f.substring(Math.max(f.lastIndexOf('/'), f.lastIndexOf('\\')) + 1);
            if (!names.contains(b)) {
                names.add(b);
            }
        }
        List<?> denials = result != null && result.get("denials") instanceof List ? (List<?>) result.get("denials") : new ArrayList<Object>();
        List<?> rules = result != null && result.get("rules") instanceof List ? (List<?>) result.get("rules") : new ArrayList<Object>();
        StringBuilder t = new StringBuilder("요약 · AI 로그: ");
        t.append(files.isEmpty() ? "바꾼 파일 없음" : "바꾼 파일 " + files.size() + "개 (" + String.join(", ", names.subList(0, Math.min(3, names.size())))
                + (names.size() > 3 ? " 외 " + (names.size() - 3) + "개" : "") + ")");
        t.append(" · ").append(tests == 0 ? (blocked > 0 ? "테스트 못 돌림(권한에 막힘)" : "테스트 안 돌림") : "테스트 " + tests + "번 · 마지막 " + (testOk ? "통과로 보임" : "실패로 보임"));
        if (result != null && result.get("cost") instanceof Number) {
            t.append(" · $").append(String.format(java.util.Locale.ROOT, "%.3f", ((Number) result.get("cost")).doubleValue()));
        } else if (result != null && result.get("tokens") instanceof Number) {
            t.append(" · 토큰 ").append(String.format(java.util.Locale.ROOT, "%,d", ((Number) result.get("tokens")).longValue()));
        }
        if (!denials.isEmpty()) {
            t.append(" · 막힌 작업 ").append(denials.size()).append("개");
        }
        m.put("text", t.toString());
        m.put("files", new ArrayList<String>(files));
        m.put("tests", tests);
        m.put("testOk", testOk);
        m.put("testBlocked", blocked);
        m.put("cost", result == null ? null : result.get("cost"));
        m.put("tokens", result == null ? null : result.get("tokens"));
        m.put("denials", new ArrayList<Object>(denials));
        m.put("rules", new ArrayList<Object>(rules));
        m.put("answer", answerOf(result));
        m.put("replies", repliesOf(result));
        return m;
    }

    private Map<String, Object> summarize(Session s, Map<String, Object> result, Map<String, Object> cp) {
        int from = Math.max(0, Math.min(s.runFrom - s.state.dropped, s.state.events.size()));
        Map<String, Object> m = summarize(new ArrayList<Map<String, Object>>(s.state.events.subList(from, s.state.events.size())), result);
        List<String> git = null;
        String scope = null;
        if (cp != null) {
            @SuppressWarnings("unchecked")
            List<String> f = (List<String>) cp.get("files");
            git = f;
            scope = "step";
        } else if (s.state.worktree == null && !s.config.workingDirectory.isEmpty()) {
            Path wd = Paths.get(s.config.workingDirectory);
            try {
                if (Git.run(wd, "rev-parse", "--git-dir").ok()) {
                    git = new ArrayList<String>();
                    for (String l : lines(Git.run(wd, "-c", "core.quotepath=false", "status", "--porcelain", "--", "."))) {
                        String f = Git.porcelainPath(l);
                        if (!f.isEmpty()) {
                            git.add(f);
                        }
                    }
                    scope = "uncommitted";
                }
            } catch (IOException e) {
                git = null;   // git을 못 쓰면 AI 로그만 보여 준다
            }
        }
        return withVerify(m, git, scope, System.currentTimeMillis() - s.runStartMs);
    }

    /** AI 로그로 본 것에 시스템이 직접 확인한 것(git 변경, 걸린 시간)을 덧붙인다 */
    static Map<String, Object> withVerify(Map<String, Object> m, List<String> git, String scope, long ms) {
        String t = String.valueOf(m.get("text"));
        StringBuilder add = new StringBuilder();
        if (git != null) {
            add.append(" · git 확인: ").append("step".equals(scope) ? "이 단계 변경 " : "커밋 안 된 변경 ").append(git.size()).append("개");
        }
        if (ms > 0) {
            long sec = ms / 1000;
            add.append(" · ").append(sec >= 60 ? sec / 60 + "분 " + sec % 60 + "초" : sec + "초");
        }
        int cut = t.indexOf(" · $") >= 0 ? t.indexOf(" · $") : t.indexOf(" · 토큰 ") >= 0 ? t.indexOf(" · 토큰 ") : t.indexOf(" · 막힌 작업") >= 0 ? t.indexOf(" · 막힌 작업") : t.length();
        m.put("text", t.substring(0, cut) + add + t.substring(cut));
        m.put("gitFiles", git);
        m.put("gitScope", scope);
        m.put("ms", ms);
        return m;
    }

    /**
     * 막힌 명령을 이 세션에서만 허용하고 이어서 다시 한다. 마지막 요약이 제안한 규칙만 받는다 (화면 밖에서 임의 규칙을 넣지 못하게).
     * 승인 대기면 방금 단계를, 실패·중단이면 그 단계를, 대화였으면 "이어서 하라"는 지시를 다시 보낸다
     */
    public Map<String, Object> allow(String id, String rule) {
        Session s = get(id);
        synchronized (s) {
            String st = s.state.status;
            if ("running".equals(st)) {
                throw new IllegalArgumentException("AI가 일하는 중이에요. 끝난 뒤 허용하세요");
            }
            Object rules = s.state.summary == null ? null : s.state.summary.get("rules");
            if (rule == null || !(rules instanceof List) || !((List<?>) rules).contains(rule) || !ChatRunner.isAllowRule(rule)) {
                throw new IllegalArgumentException("방금 막힌 명령만 허용할 수 있어요");
            }
            if (!s.state.allow.contains(rule)) {
                if (s.state.allow.size() >= 30) {
                    throw new IllegalArgumentException("허용한 명령이 30개를 넘었어요. 권한 단계를 올리는 게 나아요");
                }
                s.state.allow.add(rule);
            }
            ensureSlot(s);
            String note = "방금 막힌 명령을 사람이 허용했어요: " + rule.substring(5, rule.length() - 1)
                    + "\n막혔던 부분부터 이어서 다시 진행하세요. 이 명령은 괄호로 묶거나 ;로 다른 명령과 잇지 말고 따로 실행하세요(묶으면 다시 막혀요).";
            log(s, "info", "이 세션에서 허용: " + rule.substring(5, rule.length() - 1) + " (이 세션에만 적용)");
            if ("waiting".equals(st) && s.state.done > 0) {
                s.state.done = s.state.done - 1;
                runStep(s, s.state.done, note);
            } else if (st.matches("failed|stopped") && s.state.done < s.config.steps.size()) {
                runStep(s, s.state.done, note);
            } else {
                s.state.resumeStatus = st;
                s.runKind = "chat";
                s.runStep = -1;
                launch(s, note);
            }
            return view(s);
        }
    }

    /** "권한이 필요해요. 승인할까요?"에 예: 막힌 명령을 이 세션에서 모두 허용하고 같은 대화로 이어 간다 */
    public Map<String, Object> allowAll(String id) {
        Session s = get(id);
        synchronized (s) {
            if (!"waiting".equals(s.state.status) || !s.state.askPerm) {
                throw new IllegalArgumentException("권한 승인을 기다리는 중이 아니에요");
            }
            List<String> left = rulesLeft(s);
            if (s.state.allow.size() + left.size() > 30) {
                throw new IllegalArgumentException("허용한 명령이 30개를 넘어요. 설정에서 권한 단계를 올리는 게 나아요");
            }
            ensureSlot(s);
            resumeAllowed(s, left, "권한을 승인했어요 (이 세션에만 적용)");
            return view(s);
        }
    }

    /** 막혔던 명령을 허용 목록에 넣고 같은 대화로 이어 간다 */
    private void resumeAllowed(Session s, List<String> left, String msg) {
        synchronized (s) {
            s.state.allow.addAll(left);
            List<String> cmds = new ArrayList<String>();
            for (String r : left) {
                cmds.add(r.substring(5, r.length() - 1));
            }
            log(s, "info", msg);
            s.state.resumeStatus = s.config.steps.isEmpty() || s.state.done >= s.config.steps.size() ? "idle" : "ready";
            s.state.askText = null;
            s.state.askChat = false;
            s.state.askPerm = false;
            s.runKind = "chat";
            s.runStep = -1;
            launch(s, "사람이 막혔던 명령을 허용했어요: " + String.join(" / ", cmds)
                    + "\n막혔던 부분부터 이어서 진행하세요. 이 명령들은 괄호로 묶거나 ;로 잇지 말고 하나씩 실행하세요.\n\n" + ASK_RULE);
        }
    }

    /** 권한 질문에 아니오: 허용하지 않고 지금 답에서 멈춘다 */
    public Map<String, Object> denyPerm(String id) {
        Session s = get(id);
        synchronized (s) {
            if (!"waiting".equals(s.state.status) || !s.state.askPerm) {
                throw new IllegalArgumentException("권한 승인을 기다리는 중이 아니에요");
            }
            s.state.askText = null;
            s.state.askChat = false;
            s.state.askPerm = false;
            s.state.status = orIdle(s.state.resumeStatus);
            s.state.reviewed = false;
            log(s, "info", "권한을 허용하지 않았어요");
            persist(s);
            return view(s);
        }
    }

    // ---- 복구: 자동 재개 · 체크포인트 ----

    static final long[] RETRY_MINUTES = {10, 30, 60};
    /** 한도가 풀린 직후는 아직 막힐 수 있어 조금 기다린다 */
    static final long LIMIT_GRACE_MS = 2 * 60_000L;
    private static final Pattern RETRYABLE = Pattern.compile(
            "(?i)usage limit|rate limit|limit reached|quota|\\b429\\b|overloaded|too many requests|try again|ECONNRESET|ETIMEDOUT|network|resets? (at|in)|사용량|끊겼");

    /** "resets 1:20pm (Asia/Seoul)" 같은 말에서 풀리는 시각을 뽑는다 */
    static String limitWhen(String text) {
        java.util.regex.Matcher m = Pattern.compile("(?i)resets? (?:at |in )?([0-9]{1,2}(?::[0-9]{2})?\\s?(?:am|pm)?|[A-Z][a-z]{2} [0-9]{1,2}[^·(]*)").matcher(text == null ? "" : text);
        return m.find() ? m.group(1).trim() + "에 풀려요. " : "";
    }

    /** 한도 표시가 생기기 전 버전이 남긴 세션: 마지막 답이 한도 문구면 한도 대기로 되살린다 (풀리는 시각은 지났을 수 있어 자동 재개는 걸지 않는다) */
    static void recoverLimit(Session s) {
        if (s.state.limit != null || "running".equals(s.state.status) || "waiting".equals(s.state.status)) {
            return;
        }
        for (int i = s.state.events.size() - 1; i >= 0; i--) {
            Map<String, Object> e = s.state.events.get(i);
            Object k = e.get("kind");
            if ("me".equals(k) || "start".equals(k) || "step".equals(k)) {
                return;
            }
            if ("result".equals(k) || "error".equals(k)) {
                String t = String.valueOf(e.get("text"));
                if (ChatRunner.isLimit(t)) {
                    s.state.limit = cut(t, 300);
                }
                return;
            }
        }
    }

    /** 한도 문구에서 풀리는 시각(ms)을 뽑는다. "resets 1:20pm (Asia/Seoul)", "limit reached|1767088800". 모르면 null */
    static Long limitResetAt(String text, long now) {
        String t = text == null ? "" : text;
        java.util.regex.Matcher ep = Pattern.compile("\\|([0-9]{10})\\b").matcher(t);
        if (ep.find()) {
            long at = Long.parseLong(ep.group(1)) * 1000L;
            return at > now ? at : null;
        }
        java.util.regex.Matcher m = Pattern.compile("(?i)resets? (?:at )?([0-9]{1,2})(?::([0-9]{2}))?\\s?(am|pm)?(?:\\s*\\(([A-Za-z_]+/[A-Za-z_]+)\\))?").matcher(t);
        if (!m.find()) {
            return null;
        }
        int h = Integer.parseInt(m.group(1));
        int min = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        String ap = m.group(3);
        if (ap == null && m.group(2) == null || h > 23 || min > 59 || ap != null && (h < 1 || h > 12)) {
            return null;   // "resets 5" 같은 말은 시각인지 알 수 없다
        }
        if (ap != null) {
            h = h % 12 + ("pm".equalsIgnoreCase(ap) ? 12 : 0);
        }
        java.time.ZoneId zone;
        try {
            zone = m.group(4) == null ? java.time.ZoneId.systemDefault() : java.time.ZoneId.of(m.group(4));
        } catch (java.time.DateTimeException e) {
            zone = java.time.ZoneId.systemDefault();
        }
        java.time.ZonedDateTime n = java.time.Instant.ofEpochMilli(now).atZone(zone);
        java.time.ZonedDateTime at = n.withHour(h).withMinute(min).withSecond(0).withNano(0);
        if (!at.isAfter(n)) {
            at = at.plusDays(1);
        }
        return at.toInstant().toEpochMilli();
    }

    /** 사용량 한도로 멈춘 태스크를 같은 대화로 이어 간다 */
    public Map<String, Object> resumeLimit(String id) {
        Session s = get(id);
        synchronized (s) {
            if (s.state.limit == null || "running".equals(s.state.status)) {
                throw new IllegalArgumentException("사용량 한도로 멈춘 태스크가 아니에요");
            }
            ensureSlot(s);
            s.state.retryAt = null;
            if (("failed".equals(s.state.status) || "stopped".equals(s.state.status)) && s.state.done < s.config.steps.size()) {
                runStep(s, s.state.done, "사용량 한도로 멈췄던 단계예요. 멈춘 곳부터 이어서 하세요.");
                return view(s);
            }
            s.state.resumeStatus = s.state.status;
            s.runKind = "chat";
            s.runStep = -1;
            log(s, "me", "이어서 해 주세요");
            launch(s, "사용량 한도로 중간에 멈췄어요. 멈춘 곳부터 이어서 끝까지 하세요.\n\n" + ASK_RULE);
            return view(s);
        }
    }

    /**
     * 한도로 멈춘 태스크를 다른 도구·모델의 새 대화로 이어 간다 (ChatGPT가 한도 뒤 새 대화를 다른 모델로 여는 것처럼).
     * 같은 대화는 도구·모델의 한도에 묶여 있어 잇지 않고, 키트 기록으로 만든 인계 글을 첫 지시로 넘긴다
     */
    public Map<String, Object> resumeWith(String id, String tool, String model) {
        Session s = get(id);
        String t = tool == null || tool.trim().isEmpty() ? s.config.agent : tool.trim();
        if (!AgentEvents.TOOLS.contains(t)) {
            throw new IllegalArgumentException("모르는 AI 도구예요: " + t);
        }
        String m = ChatRunner.checkModel(model);
        synchronized (s) {
            if (s.state.limit == null || "running".equals(s.state.status)) {
                throw new IllegalArgumentException("사용량 한도로 멈춘 태스크가 아니에요");
            }
            ensureSlot(s);
            String handoff = handoff(s);
            s.state.retryAt = null;
            s.config.agent = t;
            s.config.model = m;
            s.state.sessionId = null;
            s.state.toolSessions.remove(t);
            s.state.resumeStatus = ("failed".equals(s.state.status) || "stopped".equals(s.state.status)) ? "idle" : s.state.status;
            s.runKind = "chat";
            s.runStep = -1;
            log(s, "info", "새 대화로 이어 가요: " + AgentEvents.name(t) + " · " + (m.isEmpty() ? "기본 모델" : m) + ". 앞 대화는 요약해서 넘겨요.");
            log(s, "me", "다른 모델로 이어서 해 주세요");
            launch(s, handoff + "\n\n" + ASK_RULE);
            return view(s);
        }
    }

    static final int HANDOFF_MAX = 6000;   // ChatRunner는 지시 8000자까지. 규칙 문장이 붙을 자리를 남긴다

    /** 새 대화에 넘길 인계 글: 태스크, 최근 대화(사람 말·AI 답), 바꾼 파일, 끊기기 직전 AI가 하던 말 */
    static final String LIMIT_HEAD = "[이어 하기] 앞 대화가 AI 사용량 한도로 끊겨서 새 대화로 이어 가요. 앞 대화 기록은 볼 수 없어요. ";
    static final String OTHER_PC_HEAD = "[이어 하기] 이 태스크는 다른 PC에서 하던 일이에요. 그 PC의 대화 기록은 볼 수 없어요. ";

    static String handoff(Session s) {
        return handoff(s, LIMIT_HEAD);
    }

    static String handoff(Session s, String head) {
        List<String> talk = new ArrayList<String>();
        java.util.LinkedHashSet<String> files = new java.util.LinkedHashSet<String>();
        List<String> lastTexts = new ArrayList<String>();
        for (Map<String, Object> e : s.state.events) {
            String k = String.valueOf(e.get("kind"));
            String text = e.get("text") == null ? "" : String.valueOf(e.get("text")).trim();
            if ("me".equals(k)) {
                int cut = text.indexOf("\n\n" + ATTACH_HEAD);
                talk.add("사람: " + cut(cut < 0 ? text : text.substring(0, cut) + " (이미지 첨부: " + text.substring(cut).replace("\n", " ") + ")", 1200));
                lastTexts.clear();
            } else if ("result".equals(k) && !text.isEmpty() && !ChatRunner.isLimit(text)) {
                talk.add("AI: " + cut(text, 1200));
                lastTexts.clear();
            } else if ("summary".equals(k) && Boolean.TRUE.equals(e.get("remote")) && e.get("answer") != null) {   // 다른 PC에서 받아 온 답
                talk.add("AI: " + cut(String.valueOf(e.get("answer")), 1200));
                lastTexts.clear();
            } else if ("text".equals(k) && !text.isEmpty()) {
                lastTexts.add(cut(text, 500));
            } else if ("summary".equals(k) && e.get("files") instanceof List) {
                for (Object f : (List<?>) e.get("files")) {
                    files.add(String.valueOf(f));
                }
            }
        }
        StringBuilder b = new StringBuilder(head
                + "아래 인계와 작업 폴더의 지금 상태(git status, git diff)를 먼저 확인하고, 이미 한 일은 다시 하지 말고 멈춘 곳부터 끝까지 하세요.\n\n## 태스크\n")
                .append(cut(s.config.task, 200));
        if (s.config.goal != null && !s.config.goal.trim().isEmpty()) {
            b.append("\n").append(cut(s.config.goal.trim(), 800));
        }
        if (!files.isEmpty()) {
            b.append("\n\n## 앞 대화에서 바꾼 파일\n").append(cut(String.join(", ", files), 600));
        }
        if (!lastTexts.isEmpty()) {
            b.append("\n\n## 끊기기 직전 AI가 하던 말\n");
            for (String x : lastTexts.subList(Math.max(0, lastTexts.size() - 3), lastTexts.size())) {
                b.append("- ").append(x.replace("\n", " ")).append("\n");
            }
        }
        StringBuilder recent = new StringBuilder();
        for (int i = talk.size() - 1; i >= 0; i--) {   // 최근 대화부터 남는 자리만큼, 보여 줄 때는 오래된 것부터
            String line = talk.get(i) + "\n";
            if (b.length() + recent.length() + line.length() + 40 > HANDOFF_MAX) {
                break;
            }
            recent.insert(0, line);
        }
        if (recent.length() > 0) {
            b.append("\n\n## 최근 대화 (오래된 것부터)\n").append(recent);
        }
        return b.length() > HANDOFF_MAX ? b.substring(0, HANDOFF_MAX) : b.toString().trim();
    }

    /** 사용량 제한·연결 문제로 실패하면 10·30·60분 뒤에 그 단계를 자동으로 다시 한다 (3번까지) */
    private void scheduleRetry(Session s, Map<String, Object> result) {
        StringBuilder why = new StringBuilder(result == null ? "" : String.valueOf(result.get("text")));
        int from = Math.max(0, Math.min(s.runFrom - s.state.dropped, s.state.events.size()));
        for (Map<String, Object> e : s.state.events.subList(from, s.state.events.size())) {
            if ("error".equals(e.get("kind"))) {
                why.append(' ').append(e.get("text"));
            }
        }
        if (!RETRYABLE.matcher(why).find() || s.state.retries >= RETRY_MINUTES.length) {
            s.state.retryAt = null;
            return;
        }
        long at = System.currentTimeMillis() + RETRY_MINUTES[s.state.retries] * 60_000L;
        s.state.retries++;
        s.state.retryAt = at;
        log(s, "info", "사용량·연결 문제로 멈춘 것 같아요. " + new SimpleDateFormat("HH:mm").format(new Date(at))
                + "에 이 단계를 자동으로 다시 해요 (" + s.state.retries + "/" + RETRY_MINUTES.length + "). 지금 하려면 재개를 누르세요.");
    }

    /** 자동 재개할 시각이 된 세션을 시작한다. 자리가 없으면 다음 번에 */
    void tickRetries(long now) {
        for (Session s : new ArrayList<Session>(sessions.values())) {
            synchronized (s) {
                boolean limited = s.state.limit != null && !"running".equals(s.state.status);
                if (!("failed".equals(s.state.status) || limited) || s.state.retryAt == null || s.state.retryAt > now || s.state.archivedAt != null) {
                    continue;
                }
                if (active.size() >= MAX_RUNNING) {
                    return;
                }
                if (limited) {
                    log(s, "info", "자동 재개: 사용량 한도가 풀려서 멈춘 곳부터 이어 해요.");
                    try {
                        int retries = s.state.retries;
                        resumeLimit(s.config.id);
                        s.state.retries = retries;
                    } catch (IllegalArgumentException e) {
                        s.state.retryAt = null;
                        log(s, "error", "자동 재개를 못 했어요: " + e.getMessage());
                        persist(s);
                    }
                    continue;
                }
                log(s, "info", "자동 재개: 단계 " + (s.state.done + 1) + "을 다시 해요.");
                try {
                    int retries = s.state.retries;
                    start(s.config.id, true);
                    s.state.retries = retries;
                } catch (IllegalArgumentException e) {
                    s.state.retryAt = null;
                    log(s, "error", "자동 재개를 못 했어요: " + e.getMessage());
                    persist(s);
                }
            }
        }
    }

    /** worktree 세션은 단계가 끝날 때마다 세션 브랜치에 체크포인트 커밋을 남긴다. 원래 폴더는 건드리지 않는다 */
    private Map<String, Object> checkpoint(Session s, int index) {
        if (s.state.worktree == null || !Files.isDirectory(Paths.get(s.state.worktree))) {
            return null;
        }
        try {
            return checkpointOrThrow(s, index);
        } catch (IOException e) {
            log(s, "info", "체크포인트를 남기지 못했어요 (" + e.getMessage() + ")");
            return null;
        }
    }

    private Map<String, Object> checkpointOrThrow(Session s, int index) throws IOException {
        Path wt = Paths.get(s.state.worktree);
        Map<String, Object> cp = new LinkedHashMap<String, Object>();
        cp.put("step", index + 1);
        List<String> files = new ArrayList<String>();
        if (!lines(Git.run(wt, "status", "--porcelain")).isEmpty()) {
            Git.Result add = Git.run(wt, "add", "-A");
            Git.Result c = add.ok() ? Git.run(wt, "commit", "-q", "-m", "kit 체크포인트: 단계 " + (index + 1) + " " + s.config.steps.get(index).title) : add;
            if (!c.ok()) {
                log(s, "info", "체크포인트 커밋을 못 했어요 (" + lastLine(c.out) + "). 되돌리기는 이 단계를 건너뛰어요.");
                return null;
            }
            files = lines(Git.run(wt, "-c", "core.quotepath=false", "show", "--name-only", "--format=", "HEAD"));
        }
        cp.put("commit", lastLine(Git.run(wt, "rev-parse", "HEAD").out));
        cp.put("files", files);
        cp.put("at", new SimpleDateFormat("HH:mm:ss").format(new Date()));
        List<Map<String, Object>> keep = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> o : s.state.checkpoints) {
            if (((Number) o.get("step")).intValue() < index + 1) {
                keep.add(o);
            }
        }
        keep.add(cp);
        s.state.checkpoints = keep;
        return cp;
    }

    /**
     * 세션 브랜치를 단계 N이 끝난 체크포인트로 되돌린다 (worktree만). 그 뒤 바뀐 것은 지우고, 다음 단계부터 다시 하게 한다.
     * AI 대화도 새로 시작한다 — 되돌린 뒤의 일을 기억한 채 이어 가지 않게
     */
    public Map<String, Object> restore(String id, int step, boolean confirmed) throws IOException {
        Session s = get(id);
        synchronized (s) {
            if ("running".equals(s.state.status)) {
                throw new IllegalArgumentException("실행 중에는 되돌릴 수 없어요. 먼저 중단하세요");
            }
            if (s.state.worktree == null) {
                throw new IllegalArgumentException("되돌리기는 세션 전용 worktree에서만 돼요");
            }
            Map<String, Object> cp = null;
            for (Map<String, Object> o : s.state.checkpoints) {
                if (((Number) o.get("step")).intValue() == step) {
                    cp = o;
                }
            }
            if (cp == null) {
                throw new IllegalArgumentException("단계 " + step + "의 체크포인트가 없어요");
            }
            if (!confirmed) {
                throw new NeedsConfirm((step == 0 ? "처음(worktree를 만든 때)" : "단계 " + step + "이 끝난 때") + "로 되돌릴까요?\n"
                        + "그 뒤 세션 브랜치 " + s.state.wtBranch + "에서 바뀐 것(커밋 안 한 것 포함)은 지워져요. 원래 폴더는 그대로예요."
                        + (s.state.mergedInto != null ? "\n이미 " + s.state.mergedInto + "에 합친 변경은 그쪽에 남아요." : ""));
            }
            Path wt = Paths.get(s.state.worktree);
            Git.Result r = Git.run(wt, "reset", "-q", "--hard", String.valueOf(cp.get("commit")));
            if (!r.ok()) {
                throw new IllegalArgumentException("되돌리지 못했어요: " + lastLine(r.out));
            }
            Git.run(wt, "clean", "-fdq");
            List<Map<String, Object>> keep = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> o : s.state.checkpoints) {
                if (((Number) o.get("step")).intValue() <= step) {
                    keep.add(o);
                }
            }
            s.state.checkpoints = keep;
            while (s.state.stepNotes.size() > step) {
                s.state.stepNotes.remove(s.state.stepNotes.size() - 1);
            }
            s.state.done = Math.min(step, s.config.steps.size());
            s.state.status = s.state.done >= s.config.steps.size() ? "complete" : "stopped";
            s.state.retryAt = null;
            resetSessions(s);
            conflictAt = 0;
            log(s, "info", (step == 0 ? "처음" : "단계 " + step) + "으로 되돌렸어요. 재개하면 단계 " + (s.state.done + 1) + "부터 새 대화로 다시 해요.");
            persist(s);
            return view(s);
        }
    }

    private void note(Session s, int index, Map<String, Object> result) {
        String t = result == null ? "" : String.valueOf(result.get("text")).trim();
        while (s.state.stepNotes.size() <= index) {
            s.state.stepNotes.add("");
        }
        s.state.stepNotes.set(index, t.length() > 1500 ? t.substring(0, 1500) + "…" : t);
    }

    /** 새 대화로 시작하는 단계(다른 AI 도구로 넘어감, 되돌린 뒤)에게 앞 단계 결과를 넘긴다 */
    private String priorNotes(Session s, int index) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < index && i < s.state.stepNotes.size(); i++) {
            String n = s.state.stepNotes.get(i);
            if (!n.isEmpty()) {
                sb.append("- ").append(i + 1).append("단계 \"").append(s.config.steps.get(i).title).append("\" (")
                        .append(AgentEvents.name(stepTool(s.config, i))).append("): ").append(n.replace("\n", " ")).append('\n');
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    // ---- 미리보기 ----

    /** 미리보기(개발 서버)를 띄울 폴더: AI가 일하는 폴더 (worktree면 worktree). 아직 worktree가 없으면 원래 폴더 */
    public Path previewRoot(String id) throws IOException {
        Session s = get(id);
        synchronized (s) {
            String wd = s.config.workingDirectory;
            if (wd.isEmpty()) {
                throw new IllegalArgumentException("작업 폴더가 없어요");
            }
            if (s.state.worktree != null && Files.isDirectory(Paths.get(s.state.worktree))) {
                Path root = Paths.get(s.state.repoRoot);
                return Paths.get(s.state.worktree).resolve(root.relativize(Paths.get(wd).toRealPath())).toRealPath();
            }
            return Paths.get(wd).toRealPath();
        }
    }

    // ---- 템플릿 ----

    /** 팀이 공유한 템플릿 폴더 (팀 저장소·키트 저장소의 workspace-templates). KitEnv로 만들 때만 채운다 */
    final List<Path> teamTemplateDirs = new ArrayList<Path>();

    private Path myTemplates() {
        return store.dir().resolve("templates");
    }

    static String templateFile(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 60 || !n.matches("[^\\\\/:*?\"<>|.][^\\\\/:*?\"<>|]*")) {
            throw new IllegalArgumentException("템플릿 이름은 60자 이하로, \\ / : * ? \" < > | 없이 적어 주세요");
        }
        return n + ".json";
    }

    public List<Map<String, Object>> templates() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        List<Path> dirs = new ArrayList<Path>();
        dirs.add(myTemplates());
        dirs.addAll(teamTemplateDirs);
        for (int d = 0; d < dirs.size(); d++) {
            Path dir = dirs.get(d);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (java.util.stream.Stream<Path> st = Files.list(dir)) {
                for (Path f : (Iterable<Path>) st.filter(x -> x.toString().endsWith(".json")).sorted()::iterator) {
                    try {
                        com.fasterxml.jackson.databind.JsonNode root = WorkspaceStore.JSON.readTree(f.toFile());
                        com.fasterxml.jackson.databind.JsonNode c = root.path("sessions").path(0);
                        Map<String, Object> m = new LinkedHashMap<String, Object>();
                        String file = f.getFileName().toString();
                        m.put("name", file.substring(0, file.length() - 5));
                        m.put("source", d == 0 ? "mine" : "team");
                        m.put("task", c.path("task").asText(""));
                        m.put("agent", c.path("agent").asText("claude"));
                        m.put("steps", c.path("steps").size());
                        m.put("permission", c.path("permission").asText("read"));
                        out.add(m);
                    } catch (IOException ignored) {
                        // 깨진 템플릿은 건너뛴다
                    }
                }
            } catch (IOException ignored) {
                // 폴더를 못 읽으면 건너뛴다
            }
        }
        return out;
    }

    /** 지금 세션 설정을 내 템플릿으로 저장한다. 폴더·세션 id·허용한 명령은 넣지 않는다 (내보내기와 같은 형식) */
    public Map<String, Object> saveTemplate(String id, String name) throws IOException {
        String file = templateFile(name);
        Session s = get(id);
        Map<String, Object> c;
        synchronized (s) {
            c = WorkspaceStore.JSON.convertValue(s.config, LinkedHashMap.class);
        }
        c.remove("id");
        c.put("workingDirectory", ".");
        Map<String, Object> doc = new LinkedHashMap<String, Object>();
        doc.put("schemaVersion", 1);
        doc.put("template", name.trim());
        doc.put("sessions", Collections.singletonList(c));
        Files.createDirectories(myTemplates());
        WorkspaceStore.JSON.writerWithDefaultPrettyPrinter().writeValue(myTemplates().resolve(file).toFile(), doc);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("name", name.trim());
        out.put("json", WorkspaceStore.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(doc));
        return out;
    }

    /** 템플릿으로 새 세션을 만든다. 가져오기와 같아서 바로 실행하지 않는다 (팀 템플릿의 권한을 확인하게) */
    public Map<String, Object> useTemplate(String name, String source, String workingDirectory) throws IOException {
        String file = templateFile(name);
        Path f = null;
        if ("team".equals(source)) {
            for (Path d : teamTemplateDirs) {
                if (Files.isRegularFile(d.resolve(file))) {
                    f = d.resolve(file);
                    break;
                }
            }
        } else {
            f = myTemplates().resolve(file);
        }
        if (f == null || !Files.isRegularFile(f)) {
            throw new IllegalArgumentException("템플릿이 없어요: " + name);
        }
        List<Map<String, Object>> made = importConfigs(new String(Files.readAllBytes(f), "UTF-8"), workingDirectory);
        Map<String, Object> v = made.get(0);
        Session s = get(((Config) v.get("config")).id);
        synchronized (s) {
            log(s, "info", ("team".equals(source) ? "팀 템플릿" : "내 템플릿") + " '" + name + "'으로 만들었어요.");
            persist(s);
            return view(s);
        }
    }

    public void deleteTemplate(String name) throws IOException {
        Files.deleteIfExists(myTemplates().resolve(templateFile(name)));
    }

    private void finish(Session s) {
        s.state.status = "complete";
        s.state.reviewed = false;
        log(s, "complete", "모든 단계를 마쳤어요.");
        persist(s);
    }

    static String stepPrompt(Config c, int index, String feedback) {
        return stepPrompt(c, index, feedback, null);
    }

    static String stepPrompt(Config c, int index, String feedback, String prior) {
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
        if (prior != null) {
            p.append("\n앞 단계 결과 (다른 대화·다른 AI 도구가 한 일이라 이 대화에는 없어요):\n").append(prior);
        }
        p.append("\n지금은 ").append(index + 1).append("단계 \"").append(c.steps.get(index).title).append("\"만 진행하세요.\n")
                .append("- 다음 단계는 시작하지 마세요. 사람이 확인한 뒤 따로 지시해요.\n")
                .append("- 끝나면 이 단계에서 한 일과 결과(바꾼 파일, 확인한 것, 남은 문제)를 짧게 정리하세요.\n")
                .append("- 사람이 정해야만 하는 것이 있으면 답의 마지막 줄에 `KIT-ASK: 질문 한 문장`을 쓰세요. ").append(REPLY_RULE).append('\n');
        if (feedback != null) {
            p.append("\n[사람의 수정 요청] 이 단계를 아래 요청대로 고쳐서 다시 하세요:\n").append(feedback).append('\n');
        }
        return p.toString();
    }

    // ---- 동시 실행 ----

    /** 새로 실행을 시작할 자리가 있는지. 이미 이 세션이 돌고 있으면 그대로 */
    private void ensureSlot(Session s) {
        if (s.state.archivedAt != null) {
            throw new IllegalArgumentException("보관한 태스크예요. 보관함에서 꺼낸 뒤 이어서 하세요");
        }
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
    static final Pattern VIEW_EXT = Pattern.compile("(?i).*\\.(html?|md|markdown|txt|log|json|csv|ya?ml|xml|svg|png|jpe?g|gif|webp|pdf)$");
    static final Pattern SECRET_NAME = Pattern.compile("(?i)(^\\.env(\\..*)?$|^id_(rsa|ed25519|ecdsa).*|.*\\.(pem|key|p12|pfx|jks|keystore)$|^credentials.*|^\\.netrc$|.*secret.*)");
    static final long VIEW_MAX = 8L * 1024 * 1024;

    /**
     * 대화에 나온 파일을 화면 오른쪽 칸에서 보여 줄 때 읽을 파일. 이 태스크의 작업 폴더(또는 전용 작업 폴더)와 ~/.kit/general 안의
     * 문서·그림만 준다. 비밀값 같은 이름(.env, 키 파일)과 폴더 밖 경로(링크 포함)는 막는다.
     */
    public Path viewFile(String id, String path) throws IOException {
        Session s = get(id);
        String p = path == null ? "" : path.trim();
        if (p.startsWith("~/")) {
            p = System.getProperty("user.home") + p.substring(1);
        }
        List<Path> roots = new ArrayList<Path>();
        String wd = s.config.workingDirectory;
        if (wd != null && !wd.isEmpty()) {
            roots.add(Paths.get(wd));
            Path g = TaskSync.gitRoot(wd);
            // 홈 폴더 자체를 git으로 관리하는 PC에서는 git 최상위가 홈이 되어 홈 전체가 열리므로 뺀다
            if (g != null && !Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize().startsWith(g.toAbsolutePath().normalize())) {
                roots.add(g);
            }
        }
        if (s.state.worktree != null) {
            roots.add(Paths.get(s.state.worktree));
        }
        if (generalDir != null) {
            roots.add(generalDir);
        }
        Path f = Paths.get(p);
        if (!f.isAbsolute()) {
            if (roots.isEmpty()) {
                throw new IllegalArgumentException("이 태스크의 폴더를 몰라요");
            }
            f = Paths.get(s.state.worktree != null ? runDir(s) : wd).resolve(p);
        }
        if (!Files.isRegularFile(f)) {
            throw new IllegalArgumentException("파일이 없어요: " + p);
        }
        Path real = f.toRealPath();
        String name = real.getFileName().toString();
        if (!VIEW_EXT.matcher(name).matches() || SECRET_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("화면에서 열 수 없는 파일이에요: " + name);
        }
        boolean inside = false;
        for (Path r : roots) {
            if (Files.isDirectory(r) && real.startsWith(r.toRealPath())) {
                inside = true;
                break;
            }
        }
        if (!inside) {
            throw new IllegalArgumentException("이 태스크의 폴더 밖 파일은 열지 않아요: " + p);
        }
        if (Files.size(real) > VIEW_MAX) {
            throw new IllegalArgumentException("파일이 너무 커요 (8MB 넘음)");
        }
        return real;
    }

    static String viewMime(Path f) {
        String n = f.getFileName().toString().toLowerCase(java.util.Locale.ROOT), e = n.substring(n.lastIndexOf('.') + 1);
        switch (e) {
            case "html": case "htm": return "text/html; charset=utf-8";
            case "svg": return "image/svg+xml";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "pdf": return "application/pdf";
            case "json": return "application/json; charset=utf-8";
            default: return "text/plain; charset=utf-8";
        }
    }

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
        String base = s.config.baseBranch.isEmpty() ? "HEAD" : s.config.baseBranch;
        if (!exists && !base.equals("HEAD") && !Git.run(root, "rev-parse", "--verify", "--quiet", base + "^{commit}").ok()) {
            throw new IllegalArgumentException("기준 브랜치 " + base + "를 찾지 못했어요. ⚙ 기본 설정에서 고치세요");
        }
        Git.Result r = exists ? Git.run(root, "worktree", "add", wt.toString(), branch)
                : Git.run(root, "worktree", "add", "-b", branch, wt.toString(), base);
        if (!r.ok()) {
            throw new IllegalArgumentException("worktree를 만들지 못했어요 (" + lastLine(r.out) + "). 다른 곳에서 쓰는 브랜치면 브랜치 칸을 비우거나 새 이름을 쓰세요");
        }
        s.state.worktree = wt.toString();
        s.state.repoRoot = root.toString();
        s.state.wtBranch = branch;
        s.state.prBase = s.config.baseBranch.isEmpty() ? currentBranch(root) : s.config.baseBranch.replaceFirst("^origin/", "");
        s.state.baseCommit = lastLine(Git.runOrThrow(wt, "rev-parse", "HEAD").out);
        Map<String, Object> cp0 = new LinkedHashMap<String, Object>();
        cp0.put("step", 0);
        cp0.put("commit", s.state.baseCommit);
        cp0.put("files", new ArrayList<String>());
        cp0.put("at", new SimpleDateFormat("HH:mm:ss").format(new Date()));
        s.state.checkpoints = new ArrayList<Map<String, Object>>(Collections.singletonList(cp0));
        if (s.state.sessionId != null || !s.state.toolSessions.isEmpty()) {   // Claude 대화는 폴더별로 저장돼서 새 폴더에서는 이어지지 않는다
            resetSessions(s);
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
            throw new IllegalArgumentException("Issue #" + number + "로 만든 세션이 이미 있어요" + (dup.state.archivedAt != null ? " (보관함)" : "") + ": " + dup.config.task);
        }
        if (liveCount() >= MAX_SESSIONS) {
            throw new IllegalArgumentException(fullMessage());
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
        in.permission = AgentPerms.of(kitDir, in.agent);   // 세션 전용 worktree라 원래 폴더는 안전하다. 승인 없이 고치는 실행은 시작할 때 한 번 확인한다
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
        return s.state.prBase != null ? s.state.prBase : s.state.repoRoot == null ? null : currentBranch(Paths.get(s.state.repoRoot));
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
        s.state.checkpoints = new ArrayList<Map<String, Object>>();
        resetSessions(s);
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

    // ---- 내 다른 PC와 맞추기 ----

    static final long REMOTE_BUSY_MS = 6 * 3600_000L;

    /** 다른 PC에서 지금 AI가 일하는 중인지 (그 PC가 올린 마지막 상태가 실행 중이고 6시간 안) */
    private static boolean remoteBusy(Session s) {
        return "running".equals(s.state.remoteStatus) && System.currentTimeMillis() - s.state.remoteAt < REMOTE_BUSY_MS;
    }

    private static void guardRemote(Session s) {
        if (remoteBusy(s)) {
            throw new IllegalArgumentException("💻 " + s.state.remoteDevice + "에서 AI가 이 태스크를 하는 중이에요. 그쪽이 끝나면 여기서 이어 할 수 있어요");
        }
    }

    /** 브랜치에 올릴 내용: 설정 일부, 상태, 최근 대화. 로그·권한 규칙·경로·대화 id는 넣지 않는다 */
    TaskSync.Rec record(Session s) {
        TaskSync.Rec r = new TaskSync.Rec();
        r.id = s.config.id;
        r.task = s.config.task;
        r.titleAuto = s.config.titleAuto;
        r.goal = s.config.goal;
        r.agent = s.config.agent;
        r.model = s.config.model == null ? "" : s.config.model;
        r.status = s.state.status;
        r.archived = s.state.archivedAt != null;
        List<Map<String, String>> talk = new ArrayList<Map<String, String>>();
        for (Map<String, Object> e : s.state.events) {
            String k = String.valueOf(e.get("kind"));
            String t = null;
            if ("me".equals(k) && e.get("text") != null) {
                t = String.valueOf(e.get("text"));
                int at = t.indexOf("\n\n" + ATTACH_HEAD);
                t = at < 0 ? t : t.substring(0, at) + " (이미지 첨부)";
            } else if ("summary".equals(k) && e.get("answer") != null && !String.valueOf(e.get("answer")).trim().isEmpty()) {
                t = String.valueOf(e.get("answer"));
                k = "ai";
            }
            if (t != null) {
                Map<String, String> m = new LinkedHashMap<String, String>();
                m.put("k", k);
                m.put("t", cut(t.trim(), TaskSync.TALK_CHARS));
                talk.add(m);
            }
        }
        r.talk = new ArrayList<Map<String, String>>(talk.subList(Math.max(0, talk.size() - TaskSync.TALK_MAX), talk.size()));
        boolean asking = "waiting".equals(s.state.status) && s.state.askText != null && !s.state.askPerm;
        r.ask = asking ? cut(s.state.askText, 500) : "";
        r.replies = new ArrayList<String>();
        Object rs = s.state.summary == null ? null : s.state.summary.get("replies");
        if (rs instanceof List) {
            for (Object o : (List<?>) rs) {
                if (o != null && r.replies.size() < 3) {
                    r.replies.add(cut(String.valueOf(o), 80));
                }
            }
        }
        r.review = !asking && s.state.summary != null && !s.state.reviewed;
        return r;
    }

    /** 그 PC에서 AI가 물은 질문·예상 답·검토 대기를 여기서도 바로 답할 수 있게 옮긴다. 옛 버전(값 없음)이면 그대로 둔다 */
    private static void applyWait(Session s, TaskSync.Rec r) {
        if (r.ask == null || "running".equals(s.state.status)) {
            return;
        }
        if (!r.ask.isEmpty()) {
            s.state.status = "waiting";
            s.state.askText = r.ask;
            s.state.askChat = true;   // 답하면 대화로 이어 간다 (단계 재실행 아님)
            s.state.askPerm = false;
        } else if ("waiting".equals(s.state.status) && !s.state.askPerm && s.state.askChat) {
            s.state.status = "idle";   // 그 PC에서 이미 답했다
            s.state.askText = null;
            s.state.askChat = false;
        }
        if (s.state.summary != null && r.replies != null) {
            s.state.summary.put("replies", new ArrayList<String>(r.replies));
        }
        if (r.review != null && s.state.summary != null) {
            s.state.reviewed = !r.review;
        }
    }

    /** 다른 PC가 올린 태스크를 받는다: 없으면 새로 만들고, 있으면 더 나중 것만 적용한다. 받은 것은 다시 올리지 않는다 */
    void applyRemote(Path repo, TaskSync.Rec r) {
        Session s = sessions.get(r.id);
        if (s == null) {
            if (r.deleted || r.archived || liveCount() >= MAX_SESSIONS) {
                return;   // 지우거나 보관한 태스크는 새로 가져오지 않는다
            }
            Config c = new Config();
            c.id = r.id;
            c.task = cut(r.task == null || r.task.trim().isEmpty() ? draftTitle(r.goal) : r.task.trim(), 100);
            c.titleAuto = r.titleAuto;
            c.goal = cut(r.goal == null ? "" : r.goal, 2000);
            c.agent = AgentEvents.TOOLS.contains(r.agent) ? r.agent : "claude";
            c.model = r.model == null ? "" : r.model;
            Path wd = r.sub == null || r.sub.isEmpty() || r.sub.contains("..") ? repo : repo.resolve(r.sub);
            c.workingDirectory = (Files.isDirectory(wd) ? wd : repo).toString();
            c.permission = AgentPerms.of(kitDir, c.agent);
            c.approvalMode = "none";
            State st = new State();
            st.fromDevice = r.device;
            s = new Session(c, st);
            log(s, "sync", "💻 " + r.device + "에서 만든 태스크를 받아 왔어요." + (r.talk.isEmpty() ? ""
                    : " 그 PC의 AI 대화는 넘어오지 않아서, 여기서 지시하면 아래 대화를 요약해 새 대화로 이어 가요."));
            synchronized (s) {
                remember(s, r);
                appendTalk(s, r.talk);
                applyWait(s, r);
                if (sessions.putIfAbsent(r.id, s) != null) {
                    return;   // 그사이 다른 쪽이 만들었다
                }
                saveQuiet(s);
            }
            return;
        }
        synchronized (s) {
            if (r.at <= s.state.syncAt) {
                return;   // 이미 적용했거나 여기서 더 나중에 바꿨다
            }
            remember(s, r);
            boolean running = "running".equals(s.state.status);
            if (!running) {
                if (!s.config.task.equals(r.task) && r.task != null && !r.task.trim().isEmpty()) {
                    s.config.task = cut(r.task.trim(), 100);
                }
                s.config.titleAuto = r.titleAuto;
                s.config.goal = cut(r.goal == null ? "" : r.goal, 2000);
                if (AgentEvents.TOOLS.contains(r.agent) && !r.agent.equals(s.config.agent)) {
                    s.config.agent = r.agent;
                    s.state.sessionId = null;
                }
                s.config.model = r.model == null ? "" : r.model;
                if ((r.archived || r.deleted) && s.state.archivedAt == null) {
                    s.state.retryAt = null;
                    s.state.archivedAt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss").format(new Date());
                    log(s, "sync", r.deleted ? "💻 " + r.device + "에서 지운 태스크예요. 여기 기록은 보관함에 남겨 뒀어요."
                            : "💻 " + r.device + "에서 보관했어요.");
                } else if (!r.archived && !r.deleted && s.state.archivedAt != null && liveCount() < MAX_SESSIONS) {
                    s.state.archivedAt = null;
                    log(s, "sync", "💻 " + r.device + "에서 보관함에서 꺼냈어요.");
                }
            }
            List<Map<String, String>> fresh = newTalk(s, r.talk);
            if (!fresh.isEmpty()) {
                log(s, "sync", "💻 " + r.device + "에서 이어 한 대화예요. 여기서 지시하면 요약해서 새 대화로 이어 가요.");
                appendTalk(s, fresh);
            }
            applyWait(s, r);
            saveQuiet(s);
        }
    }

    private static void remember(Session s, TaskSync.Rec r) {
        s.state.syncAt = r.at;
        s.state.remoteAt = r.at;
        s.state.remoteDevice = r.device;
        s.state.remoteDeviceId = r.deviceId;
        s.state.remoteStatus = r.status;
    }

    /** 받은 대화 중 여기 기록에 아직 없는 것 (뒤쪽에서 겹치는 부분을 뺀다) */
    private List<Map<String, String>> newTalk(Session s, List<Map<String, String>> talk) {
        if (talk == null || talk.isEmpty()) {
            return new ArrayList<Map<String, String>>();
        }
        List<Map<String, String>> mine = record(s).talk;
        int best = 0;
        for (int n = Math.min(mine.size(), talk.size()); n > 0; n--) {   // 내 끝 n개 = 받은 것 앞 n개
            if (mine.subList(mine.size() - n, mine.size()).equals(talk.subList(0, n))) {
                best = n;
                break;
            }
        }
        if (best == 0) {
            for (int i = talk.size() - 1; i >= 0; i--) {   // 받은 것 안에 내 마지막 말이 있으면 그 뒤만
                if (!mine.isEmpty() && talk.get(i).equals(mine.get(mine.size() - 1))) {
                    return new ArrayList<Map<String, String>>(talk.subList(i + 1, talk.size()));
                }
            }
        }
        return new ArrayList<Map<String, String>>(talk.subList(best, talk.size()));
    }

    private void appendTalk(Session s, List<Map<String, String>> talk) {
        if (talk == null || talk.isEmpty()) {
            return;
        }
        for (Map<String, String> m : talk) {
            Map<String, Object> e = new LinkedHashMap<String, Object>();
            if ("ai".equals(m.get("k"))) {
                e.put("kind", "summary");
                e.put("answer", m.get("t"));
                e.put("remote", true);
            } else {
                e.put("kind", "me");
                e.put("text", m.get("t"));
            }
            add(s, e);
        }
        s.state.handoff = true;
        if (s.state.summary == null) {   // 보드에서 "시작 전"이 아니라 한 일이 있는 태스크로
            Map<String, Object> sum = new LinkedHashMap<String, Object>();
            sum.put("text", "다른 PC에서 한 작업");
            sum.put("remote", true);
            s.state.summary = sum;
        }
    }

    /** 받은 것을 저장만 하고 다시 올리지 않는다 */
    private void saveQuiet(Session s) {
        try {
            store.save(s.config, s.state);
        } catch (IOException ignored) {
            // 다음 저장 때 다시
        }
        if (sync != null) {
            sync.applied(s.config.workingDirectory, record(s));
        }
    }

    /** 화면: 이 폴더의 동기화 상태 */
    public Map<String, Object> syncStatus(String dir) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("on", sync != null && dir != null && sync.enabledRoot(dir) != null);
        m.put("device", sync == null ? null : sync.deviceName);
        m.put("error", sync == null ? null : sync.lastError);
        m.put("lastPull", sync == null || sync.lastPull == 0 ? null : sync.lastPull);
        if (sync != null) {
            sync.pokeNow();
        }
        return m;
    }

    /** 다른 PC가 올린 것을 받고, 브랜치에 없거나 여기가 더 나중인 태스크는 올릴 줄에 넣는다 */
    void syncPull() {
        if (sync == null) {
            return;
        }
        sync.pull(this::applyRemote);
        for (Session s : new ArrayList<Session>(sessions.values())) {
            synchronized (s) {
                if (!"running".equals(s.state.status) && sync.reconcile(s.config.workingDirectory, record(s), s.state.syncAt)) {
                    persist(s);
                }
            }
        }
    }

    /** 동기화를 켠 뒤: 이 저장소의 태스크를 모두 올릴 줄에 넣고 바로 받는다 */
    void syncTurnedOn() {
        if (sync == null) {
            return;
        }
        sync.forgetRepos();
        sync.resetDigests();
        for (Session s : sessions.values()) {
            synchronized (s) {
                persist(s);
            }
        }
        sync.pokeNow();
    }

    // ---- 도움 ----

    Session get(String id) {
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
        if (sync != null) {
            Long at = sync.offer(s.config.workingDirectory, record(s));
            if (at != null) {   // 내가 올린 게 가장 최근 상태
                s.state.syncAt = at;
                s.state.remoteStatus = null;
            }
        }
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
