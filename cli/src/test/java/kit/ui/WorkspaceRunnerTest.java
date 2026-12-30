package kit.ui;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import kit.core.Git;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WorkspaceRunnerTest {

    @TempDir Path tmp;
    FakeAgent agent;
    WorkspaceRunner w;

    /** 가짜 AI: 실행마다 미리 정한 결과(ok, fail, deny, hang)를 낸다 */
    static final class FakeAgent implements WorkspaceRunner.Agent {
        final List<String> prompts = Collections.synchronizedList(new ArrayList<String>());
        final List<String> sessions = Collections.synchronizedList(new ArrayList<String>());
        final List<String> dirs = Collections.synchronizedList(new ArrayList<String>());
        final Deque<String> outcomes = new ArrayDeque<String>();
        final Map<String, String[]> runs = new ConcurrentHashMap<String, String[]>();   // id -> {outcome, stopped}

        final List<String> tools = Collections.synchronizedList(new ArrayList<String>());

        public synchronized String start(String tool, String dir, String prompt, String sessionId, String permission) {
            tools.add(tool);
            prompts.add(prompt);
            sessions.add(String.valueOf(sessionId));
            dirs.add(dir);
            String id = "run" + prompts.size();
            String outcome = outcomes.isEmpty() ? "ok" : outcomes.poll();
            if (outcome.startsWith("write:")) {   // AI가 파일을 고친 것처럼 작업 폴더에 쓴다
                for (String f : outcome.substring(6).split(",")) {
                    try {
                        Files.write(Paths.get(dir).resolve(f), ("// " + id + "\n").getBytes("UTF-8"));
                    } catch (java.io.IOException e) {
                        throw new IllegalStateException(e);
                    }
                }
                outcome = "ok";
            }
            runs.put(id, new String[]{outcome, "no"});
            return id;
        }

        public Map<String, Object> poll(String runId, int from) {
            String[] r = runs.get(runId);
            List<Map<String, Object>> ev = new ArrayList<Map<String, Object>>();
            boolean done = true;
            if ("yes".equals(r[1])) {
                ev.add(event("error", "멈췄어요"));
            } else if ("hang".equals(r[0])) {
                done = false;
            } else if ("fail".equals(r[0])) {
                ev.add(event("error", "답을 받지 못했어요"));
            } else {
                ev.add(event("text", "했어요"));
                Map<String, Object> res = event("result", "했어요");
                res.put("ok", true);
                res.put("denials", "deny".equals(r[0]) ? Arrays.asList("파일 수정: A.java") : new ArrayList<String>());
                ev.add(res);
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("events", from == 0 ? ev : new ArrayList<Map<String, Object>>());
            out.put("next", ev.size());
            out.put("done", done);
            out.put("sessionId", "11111111-aaaa");
            return out;
        }

        public boolean stop(String runId) {
            runs.get(runId)[1] = "yes";
            return true;
        }

        int calls() {
            return prompts.size();
        }

        static Map<String, Object> event(String kind, String text) {
            Map<String, Object> e = new LinkedHashMap<String, Object>();
            e.put("kind", kind);
            e.put("text", text);
            return e;
        }
    }

    @BeforeEach
    void setUp() {
        agent = new FakeAgent();
        w = newRunner();
    }

    WorkspaceRunner newRunner() {
        WorkspaceRunner r = new WorkspaceRunner(new WorkspaceStore(tmp.resolve("ws")), agent);
        r.pollMillis = 5;
        return r;
    }

    String session(String approvalMode, String permission, int approvalAt, String... steps) throws Exception {
        String id = (String) ((WorkspaceRunner.Config) w.create(tmp.toString()).get("config")).id;
        WorkspaceRunner.Config c = new WorkspaceRunner.Config();
        c.task = "결제 고도화";
        c.goal = "정합성 개선";
        c.workingDirectory = tmp.toString();
        c.permission = permission;
        c.approvalMode = approvalMode;
        for (int i = 0; i < steps.length; i++) {
            WorkspaceRunner.Step s = new WorkspaceRunner.Step();
            s.title = steps[i];
            s.requiresApproval = i + 1 == approvalAt;
            c.steps.add(s);
        }
        w.save(id, c);
        return id;
    }

    String await(String id, String status) throws Exception {
        String now = "";
        for (int i = 0; i < 400; i++) {
            now = (String) w.poll(id, 0).get("status");
            if (status.equals(now)) {
                Thread.sleep(30);   // 상태가 바뀐 뒤 엔진이 혼자 다음 단계를 시작하지 않는지 잠깐 더 본다
                return (String) w.poll(id, 0).get("status");
            }
            Thread.sleep(10);
        }
        return now;
    }

    @Test
    void 지정한_단계에서_멈추고_승인_전에는_다음_단계를_실행하지_않는다() throws Exception {
        String id = session("custom", "read", 3, "분석", "구현", "테스트", "검토");
        w.start(id, false);
        assertEquals("waiting", await(id, "waiting"));
        assertEquals(3, agent.calls(), "1~3단계만 실행");
        assertEquals(3, w.poll(id, 0).get("done"));
        Thread.sleep(100);
        assertEquals(3, agent.calls(), "기다려도 4단계는 시작되지 않는다");

        w.approve(id);
        assertEquals("complete", await(id, "complete"));
        assertEquals(4, agent.calls());
        assertTrue(agent.prompts.get(3).contains("4단계 \"검토\"만 진행"), agent.prompts.get(3));
        assertEquals("null", agent.sessions.get(0), "첫 단계는 새 대화");
        assertEquals("11111111-aaaa", agent.sessions.get(1), "다음 단계는 같은 대화를 이어 간다");
    }

    @Test
    void 최종_승인_방식은_마지막_단계_뒤에_멈춘다() throws Exception {
        String id = session("end", "read", 0, "분석", "구현");
        w.start(id, false);
        assertEquals("waiting", await(id, "waiting"));
        assertEquals(2, agent.calls());
        w.approve(id);
        assertEquals("complete", await(id, "complete"));
        assertEquals(2, agent.calls(), "최종 승인 뒤에는 더 실행하지 않는다");
    }

    @Test
    void 모든_단계_승인과_승인_없음() throws Exception {
        String all = session("all", "read", 0, "a", "b");
        w.start(all, false);
        assertEquals("waiting", await(all, "waiting"));
        assertEquals(1, agent.calls());

        String none = session("none", "read", 0, "a", "b", "c");
        w.start(none, false);
        assertEquals("complete", await(none, "complete"));
        assertEquals(4, agent.calls(), "승인 없음은 끝까지 (앞 세션 1 + 3)");
    }

    @Test
    void 실패하면_다음_단계로_가지_않고_다시_하면_그_단계부터() throws Exception {
        String id = session("none", "read", 0, "a", "b", "c");
        agent.outcomes.addAll(Arrays.asList("ok", "fail"));
        w.start(id, false);
        assertEquals("failed", await(id, "failed"));
        assertEquals(2, agent.calls());
        assertEquals(1, w.poll(id, 0).get("done"));

        w.start(id, false);
        assertEquals("complete", await(id, "complete"));
        assertTrue(agent.prompts.get(2).contains("2단계 \"b\"만 진행"), "실패한 단계부터 다시");
    }

    @Test
    void 중단하면_다음_단계가_돌지_않고_재개하면_같은_단계를_다시() throws Exception {
        String id = session("none", "edit", 0, "a", "b");
        agent.outcomes.add("hang");
        w.start(id, true);
        assertEquals("running", await(id, "running"));
        w.stop(id);
        assertEquals("stopped", await(id, "stopped"));
        assertEquals(1, agent.calls());
        assertEquals(0, w.poll(id, 0).get("done"));

        w.start(id, true);
        assertEquals("complete", await(id, "complete"));
        assertTrue(agent.prompts.get(1).contains("1단계 \"a\"만 진행"));
    }

    @Test
    void 수정_요청은_방금_단계를_요청을_더해_다시_실행() throws Exception {
        String id = session("custom", "read", 1, "a", "b");
        w.start(id, false);
        assertEquals("waiting", await(id, "waiting"));
        w.send(id, "테스트 케이스도 넣어 줘");   // 승인 대기 중 지시 = 수정 요청
        assertEquals("waiting", await(id, "waiting"));
        assertEquals(2, agent.calls());
        assertTrue(agent.prompts.get(1).contains("1단계 \"a\"만 진행") && agent.prompts.get(1).contains("테스트 케이스도 넣어 줘"));
        assertEquals(1, w.poll(id, 0).get("done"));
    }

    @Test
    void 권한_거부가_있으면_승인_없음이어도_멈춘다() throws Exception {
        String id = session("none", "read", 0, "a", "b");
        agent.outcomes.add("deny");
        w.start(id, false);
        assertEquals("waiting", await(id, "waiting"));
        assertEquals(1, agent.calls());
    }

    @Test
    void 승인_없이_파일_수정까지면_시작_전에_확인을_받는다() throws Exception {
        String id = session("none", "edit", 0, "a");
        assertThrows(WorkspaceRunner.NeedsConfirm.class, () -> w.start(id, false));
        assertEquals(0, agent.calls());
    }

    @Test
    void 단계_없이_대화만_하고_실행_중에는_설정을_못_바꾼다() throws Exception {
        String id = (String) ((WorkspaceRunner.Config) w.create(tmp.toString()).get("config")).id;
        agent.outcomes.add("hang");
        w.send(id, "이 프로젝트 구조 알려줘");
        assertEquals("running", await(id, "running"));
        assertThrows(IllegalArgumentException.class, () -> w.send(id, "또"));
        WorkspaceRunner.Config c = new WorkspaceRunner.Config();
        c.task = "x";
        assertThrows(IllegalArgumentException.class, () -> w.save(id, c));
        w.stop(id);
        assertEquals("idle", await(id, "idle"));
        w.send(id, "다시");
        assertEquals("idle", await(id, "idle"));
        assertEquals("11111111-aaaa", agent.sessions.get(1), "대화를 이어 간다");
    }

    @Test
    void 화면을_다시_켜면_설정과_기록이_남고_실행_중이던_것은_멈춤() throws Exception {
        String id = session("none", "edit", 0, "a", "b");
        agent.outcomes.add("hang");
        w.start(id, true);
        assertEquals("running", await(id, "running"));

        WorkspaceRunner again = newRunner();
        Map<String, Object> v = again.poll(id, 0);
        assertEquals("stopped", v.get("status"));
        assertEquals("결제 고도화", ((WorkspaceRunner.Config) v.get("config")).task);
        assertFalse(((List<?>) v.get("events")).isEmpty());
    }

    @Test
    void 설정_검사() {
        WorkspaceRunner.Config old = new WorkspaceRunner.Config();
        old.id = "ws-test";
        WorkspaceRunner.Config c = new WorkspaceRunner.Config();
        c.task = "x";
        c.agent = "chatgpt";
        assertThrows(IllegalArgumentException.class, () -> WorkspaceRunner.validate(c, old), "claude·codex·gemini만");
        c.agent = "codex";
        assertEquals("codex", WorkspaceRunner.validate(c, old).agent);
        c.agent = "claude";
        c.workingDirectory = "relative/dir";
        assertThrows(IllegalArgumentException.class, () -> WorkspaceRunner.validate(c, old), "전체 경로만");
        c.workingDirectory = "";
        c.permission = "all";
        assertThrows(IllegalArgumentException.class, () -> WorkspaceRunner.validate(c, old));
        assertThrows(IllegalArgumentException.class, () -> w.poll("../x", 0), "이상한 id는 거부");
    }

    // ---- 동시 실행 · worktree · 충돌 ----

    String sessionIn(String dir, String isolation, String permission, String branch, String... steps) throws Exception {
        String id = (String) ((WorkspaceRunner.Config) w.create(dir).get("config")).id;
        WorkspaceRunner.Config c = new WorkspaceRunner.Config();
        c.task = "작업 " + id;
        c.workingDirectory = dir;
        c.permission = permission;
        c.approvalMode = "none";
        c.isolation = isolation;
        c.branch = branch;
        for (String t : steps) {
            WorkspaceRunner.Step st = new WorkspaceRunner.Step();
            st.title = t;
            c.steps.add(st);
        }
        w.save(id, c);
        return id;
    }

    Path repo() throws Exception {
        assumeTrue(Git.available(), "git이 없으면 건너뜀");
        Path repo = Files.createDirectories(tmp.resolve("repo"));
        Git.runOrThrow(repo, "init", "-q", "-b", "main");
        Git.runOrThrow(repo, "config", "user.email", "t@example.com");   // 이 임시 저장소에만
        Git.runOrThrow(repo, "config", "user.name", "t");
        Git.runOrThrow(repo, "config", "commit.gpgsign", "false");
        Files.write(repo.resolve("A.java"), "class A {}\n".getBytes("UTF-8"));
        Git.runOrThrow(repo, "add", "A.java");
        Git.runOrThrow(repo, "-c", "user.email=t@example.com", "-c", "user.name=t", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "init");
        return repo;
    }

    @Test
    void 동시에_4개까지만_실행하고_자리가_나면_다음_세션이_시작된다() throws Exception {
        String[] ids = new String[5];
        for (int i = 0; i < 5; i++) {
            ids[i] = sessionIn(tmp.toString(), "shared", "read", "", "오래 걸리는 일");
            agent.outcomes.add("hang");
        }
        for (int i = 0; i < 4; i++) {
            w.start(ids[i], false);
        }
        assertEquals(4, w.running());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> w.start(ids[4], false));
        assertTrue(e.getMessage().contains("4개"));
        assertThrows(IllegalArgumentException.class, () -> w.send(ids[4], "이것도 해줘"), "자유 지시도 자리를 쓴다");
        w.stop(ids[0]);
        await(ids[0], "stopped");
        assertEquals(3, w.running());
        w.start(ids[4], false);
        assertEquals("running", w.poll(ids[4], 0).get("status"));
    }

    @Test
    void worktree_세션은_전용_폴더와_브랜치에서_일하고_겹친_파일을_알린다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "A 고치기");
        String b = sessionIn(repo.toString(), "worktree", "edit", "feat/b", "A와 B 고치기");
        agent.outcomes.add("write:A.java");
        w.start(a, true);
        await(a, "complete");
        agent.outcomes.add("write:A.java,B.java");
        w.start(b, true);
        await(b, "complete");

        Path wtA = Paths.get(agent.dirs.get(0)), wtB = Paths.get(agent.dirs.get(1));
        assertNotEquals(wtA, wtB);
        assertTrue(wtA.startsWith(tmp.resolve("ws").resolve("worktrees")), "worktree는 키트 폴더 아래에: " + wtA);
        assertEquals("kit/" + a, Git.runOrThrow(wtA, "rev-parse", "--abbrev-ref", "HEAD").out);
        assertEquals("feat/b", Git.runOrThrow(wtB, "rev-parse", "--abbrev-ref", "HEAD").out);
        assertEquals("", Git.runOrThrow(repo, "status", "--porcelain").out, "원래 폴더는 그대로");
        assertTrue(agent.prompts.get(0).contains("전용 git worktree"));

        Map<String, Object> c = w.conflicts();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> alerts = (List<Map<String, Object>>) c.get("alerts");
        assertEquals(1, alerts.size(), String.valueOf(alerts));
        assertEquals("files", alerts.get(0).get("kind"));
        assertEquals(Arrays.asList("A.java"), alerts.get(0).get("files"));
        assertEquals(new java.util.HashSet<Object>(Arrays.asList(a, b)), new java.util.HashSet<Object>((List<?>) alerts.get(0).get("sessions")));

        // 원래 폴더에서도 B.java를 고치면 B 세션과 겹친다고 알린다
        Files.write(repo.resolve("B.java"), "class B {}\n".getBytes("UTF-8"));
        w.save(b, (WorkspaceRunner.Config) w.poll(b, 0).get("config"));   // 캐시 무효화 없이도 3초 뒤엔 갱신되지만 테스트는 바로 본다
        Thread.sleep(3100);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> again = (List<Map<String, Object>>) w.conflicts().get("alerts");
        assertTrue(again.stream().anyMatch(x -> "main".equals(x.get("kind")) && ((List<?>) x.get("files")).contains("B.java")), String.valueOf(again));
    }

    @Test
    void worktree는_커밋_안_한_변경이_있으면_정리하지_않고_브랜치는_남긴다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:C.java");
        w.start(a, true);
        await(a, "complete");
        Path wt = Paths.get(agent.dirs.get(0));

        WorkspaceRunner.Config c = (WorkspaceRunner.Config) w.poll(a, 0).get("config");
        c.isolation = "shared";
        assertThrows(IllegalArgumentException.class, () -> w.save(a, c), "worktree가 있으면 작업 방식을 못 바꾼다");
        assertThrows(IllegalArgumentException.class, () -> w.cleanup(a), "새 파일이 있으면 지우지 않는다");
        assertTrue(Files.exists(wt.resolve("C.java")));

        Git.runOrThrow(wt, "add", "C.java");
        Git.runOrThrow(wt, "-c", "user.email=t@example.com", "-c", "user.name=t", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "c");
        w.cleanup(a);
        assertFalse(Files.exists(wt));
        assertTrue(Git.run(repo, "rev-parse", "--verify", "--quiet", "refs/heads/kit/" + a).ok(), "브랜치는 남는다");
        w.delete(a);
    }

    @Test
    void 같은_폴더를_쓰는_수정_세션이_함께_돌면_알린다() throws Exception {
        String a = sessionIn(tmp.toString(), "shared", "edit", "", "하나");
        String b = sessionIn(tmp.toString(), "shared", "edit", "", "둘");
        sessionIn(tmp.toString(), "shared", "read", "", "읽기만은 빼고");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> idle = (List<Map<String, Object>>) w.conflicts().get("alerts");
        assertTrue(idle.isEmpty(), "아무것도 안 돌면 조용히");
        agent.outcomes.add("hang");
        w.start(a, true);
        Thread.sleep(3100);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> alerts = (List<Map<String, Object>>) w.conflicts().get("alerts");
        assertEquals(1, alerts.size());
        assertEquals("folder", alerts.get(0).get("kind"));
        assertEquals(new java.util.HashSet<Object>(Arrays.asList(a, b)), new java.util.HashSet<Object>((List<?>) alerts.get(0).get("sessions")));
        w.stop(a);
        await(a, "stopped");   // 실행 스레드가 저장을 끝낸 뒤 끝내야 Windows에서 임시 폴더를 지울 수 있다
    }

    // ---- 변경 보기 · 합치기 ----

    @SuppressWarnings("unchecked")
    @Test
    void 변경_보기는_고친_파일과_새_파일을_diff로_보여_준다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:A.java,New.java");
        w.start(a, true);
        await(a, "complete");
        Map<String, Object> c = w.changes(a);
        assertEquals("main", c.get("target"));
        assertEquals(Boolean.TRUE, c.get("uncommitted"));
        List<Map<String, Object>> files = (List<Map<String, Object>>) c.get("files");
        assertEquals(2, files.size(), String.valueOf(files));
        assertEquals("A.java", files.get(0).get("path"));
        assertEquals("modified", files.get(0).get("kind"));
        assertEquals("New.java", files.get(1).get("path"));
        assertEquals("new", files.get(1).get("kind"));
        String diff = (String) c.get("diff");
        assertTrue(diff.contains("-class A {}") && diff.contains("+// run1") && diff.contains("새 파일 New.java"), diff);
        assertThrows(IllegalArgumentException.class, () -> w.changes(sessionIn(tmp.toString(), "shared", "read", "", "x")), "worktree가 아니면 거절");
    }

    @Test
    void 합치기는_확인을_받고_커밋한_뒤_원래_브랜치에_합친다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:A.java");
        w.start(a, true);
        await(a, "complete");
        assertThrows(IllegalArgumentException.class, () -> w.merge(a, "", true), "커밋 안 한 변경이 있으면 메시지가 필요");
        WorkspaceRunner.NeedsConfirm ask = assertThrows(WorkspaceRunner.NeedsConfirm.class, () -> w.merge(a, "A 고침", false));
        assertTrue(ask.getMessage().contains("main") && ask.getMessage().contains("kit/" + a), ask.getMessage());
        assertEquals("class A {}", new String(Files.readAllBytes(repo.resolve("A.java")), "UTF-8").trim(), "확인 전에는 그대로");

        Map<String, Object> v = w.merge(a, "A 고침", true);
        assertEquals("main", v.get("mergedInto"));
        assertTrue(new String(Files.readAllBytes(repo.resolve("A.java")), "UTF-8").contains("// run1"), "원래 폴더에 반영");
        assertEquals("", Git.runOrThrow(repo, "status", "--porcelain").out);
        assertTrue(Git.runOrThrow(repo, "log", "--format=%s", "-2").out.contains("A 고침"));
        @SuppressWarnings("unchecked")
        List<?> left = (List<?>) w.changes(a).get("files");
        assertTrue(left.isEmpty(), "합친 뒤의 변경 보기는 새로 한 일만: " + left);
        assertThrows(IllegalArgumentException.class, () -> w.merge(a, "", true), "합칠 게 없으면 거절");
        w.cleanup(a);   // 다 합쳤으니 정리도 된다
    }

    @Test
    void 충돌이_나면_합치지_않고_원래_폴더를_그대로_둔다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:A.java");
        w.start(a, true);
        await(a, "complete");
        Files.write(repo.resolve("A.java"), "class A { int x; }\n".getBytes("UTF-8"));   // 그사이 원래 브랜치도 같은 줄을 고침
        Git.runOrThrow(repo, "commit", "-q", "-am", "main에서 A 수정");
        String before = Git.runOrThrow(repo, "rev-parse", "HEAD").out;

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> w.merge(a, "A 고침", true));
        assertTrue(e.getMessage().contains("충돌") && e.getMessage().contains("A.java"), e.getMessage());
        assertEquals(before, Git.runOrThrow(repo, "rev-parse", "HEAD").out);
        assertEquals("", Git.runOrThrow(repo, "status", "--porcelain").out, "merge --abort로 원래대로");
        assertEquals("class A { int x; }", new String(Files.readAllBytes(repo.resolve("A.java")), "UTF-8").trim());
    }

    @Test
    void 원래_폴더의_커밋_안_한_변경과_겹치면_합치지_않는다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:A.java");
        w.start(a, true);
        await(a, "complete");
        Files.write(repo.resolve("A.java"), "class A { /* 작업 중 */ }\n".getBytes("UTF-8"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> w.merge(a, "A 고침", true));
        assertTrue(e.getMessage().contains("A.java"), e.getMessage());
        assertEquals("class A { /* 작업 중 */ }", new String(Files.readAllBytes(repo.resolve("A.java")), "UTF-8").trim(), "사람의 작업은 그대로");
    }

    // ---- Codex·Gemini · 팀 공유 ----

    static WorkspaceRunner.Config copy(Object c) throws Exception {
        return WorkspaceStore.JSON.readValue(WorkspaceStore.JSON.writeValueAsString(c), WorkspaceRunner.Config.class);
    }

    @Test
    void 고른_AI_도구로_실행하고_도구를_바꾸면_새_대화로() throws Exception {
        String a = sessionIn(tmp.toString(), "shared", "read", "", "하나");
        WorkspaceRunner.Config c = copy(w.poll(a, 0).get("config"));   // 화면처럼 사본을 고쳐 보낸다
        c.agent = "codex";
        w.save(a, c);
        w.start(a, false);
        await(a, "complete");
        assertEquals("codex", agent.tools.get(0));
        assertEquals(Boolean.TRUE, w.poll(a, 0).get("hasSession"));
        c = copy(w.poll(a, 0).get("config"));
        c.agent = "gemini";
        w.save(a, c);
        assertEquals(Boolean.FALSE, w.poll(a, 0).get("hasSession"), "도구마다 대화 기록이 따로라 이어 가지 않는다");
        assertEquals("ready", w.poll(a, 0).get("status"), "도구를 바꾸면 단계도 처음부터");
        w.start(a, false);
        await(a, "complete");
        assertEquals("gemini", agent.tools.get(1));
        assertEquals("null", agent.sessions.get(1));
        c.agent = "chatgpt";
        WorkspaceRunner.Config bad = c;
        assertThrows(IllegalArgumentException.class, () -> w.save(a, bad));
    }

    @Test
    void 팀이_보낸_설정_파일을_가져오면_내_폴더로_세션이_생긴다() throws Exception {
        String file = "{\"schemaVersion\":1,\"project\":\"shop\",\"sessions\":["
                + "{\"id\":\"ws-x\",\"task\":\"결제 리팩터링\",\"goal\":\"정리\",\"agent\":\"codex\",\"branch\":\"feat/pay\",\"workingDirectory\":\".\","
                + "\"isolation\":\"worktree\",\"permission\":\"edit\",\"approvalMode\":\"all\",\"steps\":[{\"id\":\"s1\",\"title\":\"분석\",\"requiresApproval\":true}]},"
                + "{\"task\":\"질문만\",\"agent\":\"gemini\",\"steps\":[]}]}";
        List<Map<String, Object>> made = w.importConfigs(file, tmp.toString());
        assertEquals(2, made.size());
        WorkspaceRunner.Config c = (WorkspaceRunner.Config) made.get(0).get("config");
        assertEquals("결제 리팩터링", c.task);
        assertEquals(tmp.toString(), c.workingDirectory, "경로는 받는 사람 폴더로");
        assertEquals("codex", c.agent);
        assertEquals("worktree", c.isolation);
        assertNotEquals("ws-x", c.id, "id는 새로 만든다");
        assertEquals("ready", made.get(0).get("status"));
        assertEquals("idle", made.get(1).get("status"));
        assertEquals(2, w.list().size());

        String broken = file.replace("\"agent\":\"gemini\"", "\"agent\":\"chatgpt\"");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> w.importConfigs(broken, tmp.toString()));
        assertTrue(e.getMessage().startsWith("2번째 세션(질문만)"), e.getMessage());
        assertEquals(2, w.list().size(), "하나라도 틀리면 아무것도 만들지 않는다");
        assertThrows(IllegalArgumentException.class, () -> w.importConfigs("{\"sessions\":[]}", tmp.toString()), "키트 파일이 아님");
        assertThrows(IllegalArgumentException.class, () -> w.importConfigs(file, "relative/dir"), "폴더는 전체 경로");
    }

    /** 가짜 GitHub: Issue 12번 하나가 배정돼 있고, PR을 만들면 요청을 기록한다 */
    static final class FakeHub extends GitHubWork {
        boolean login = true;
        final List<String[]> prs = new ArrayList<String[]>();

        static Issue twelve() {
            Issue i = new Issue();
            i.number = 12;
            i.title = "Order cancel API 주문 취소";
            i.body = "주문을 취소하면 재고를 되돌린다";
            i.url = "https://github.com/acme/shop/issues/12";
            i.labels.add("feature");
            return i;
        }

        @Override
        public List<Issue> myIssues(Path dir) {
            return Collections.singletonList(twelve());
        }

        @Override
        public Issue issue(Path dir, int number) {
            if (number != 12) {
                throw new IllegalArgumentException("없음");
            }
            return twelve();
        }

        @Override
        public boolean loggedIn(Path dir) {
            return login;
        }

        @Override
        public String createPr(Path dir, String base, String head, String title, String body) {
            prs.add(new String[]{base, head, title, body});
            return "https://github.com/acme/shop/pull/7";
        }
    }

    /** origin 은 GitHub 주소로 보이지만 푸시는 로컬 bare 저장소로 간다 */
    Path githubRepo() throws Exception {
        Path repo = repo();
        Path bare = tmp.resolve("origin.git");
        Git.runOrThrow(null, "init", "-q", "--bare", bare.toString());
        Git.runOrThrow(repo, "remote", "add", "origin", "https://github.com/acme/shop.git");
        Git.runOrThrow(repo, "remote", "set-url", "--push", "origin", bare.toString());
        return repo;
    }

    String issueSession(Path repo, FakeHub hub) throws Exception {
        w.github = hub;
        return ((WorkspaceRunner.Config) w.fromIssue(repo.toString(), 12).get("config")).id;
    }

    @Test
    void 배정된_Issue로_worktree_세션을_만들고_같은_Issue는_다시_만들지_않는다() throws Exception {
        Path repo = githubRepo();
        FakeHub hub = new FakeHub();
        w.github = hub;
        Map<String, Object> v = w.fromIssue(repo.toString(), 12);
        WorkspaceRunner.Config c = (WorkspaceRunner.Config) v.get("config");
        assertEquals("#12 Order cancel API 주문 취소", c.task);
        assertEquals("주문을 취소하면 재고를 되돌린다", c.goal);
        assertEquals("worktree", c.isolation);
        assertEquals("issue-12-order-cancel-api", c.branch);
        assertEquals("none", c.approvalMode, "자동 진행이 기본");
        assertEquals("test", c.permission, "전용 worktree에서 고치고 테스트까지");
        assertEquals(4, c.steps.size(), "Step 초안");
        assertEquals("구현", c.steps.get(1).title);
        assertEquals("ready", w.poll(c.id, 0).get("status"));
        assertThrows(WorkspaceRunner.NeedsConfirm.class, () -> w.start(c.id, false), "승인 없이 고치는 실행은 시작할 때 한 번 확인");
        assertEquals(12, c.issueNumber);
        assertEquals("https://github.com/acme/shop/issues/12", c.issueUrl);
        assertEquals(c.id, w.myIssues(repo.toString()).get(0).get("session"), "이미 만든 Issue에는 세션 id");
        assertThrows(IllegalArgumentException.class, () -> w.fromIssue(repo.toString(), 12), "같은 Issue로 두 번 만들지 않음");
        assertThrows(IllegalArgumentException.class, () -> w.fromIssue("relative", 12), "폴더는 전체 경로");

        WorkspaceRunner.Config forged = WorkspaceStore.JSON.readValue(WorkspaceStore.JSON.writeValueAsString(c), WorkspaceRunner.Config.class);
        forged.issueUrl = "javascript:alert(1)";
        assertEquals("", ((WorkspaceRunner.Config) w.save(c.id, forged).get("config")).issueUrl, "GitHub Issue 주소만 남긴다");
    }

    @Test
    void PR은_확인을_받고_푸시한_뒤_Issue를_닫는_본문으로_만들고_병합은_하지_않는다() throws Exception {
        Path repo = githubRepo();
        FakeHub hub = new FakeHub();
        String id = issueSession(repo, hub);
        agent.outcomes.add("write:A.java");
        w.start(id, true);
        assertEquals("complete", await(id, "complete"));
        assertTrue(agent.prompts.get(0).contains("맡은 GitHub Issue: #12"), agent.prompts.get(0));

        Map<String, Object> d = w.prDraft(id);
        assertEquals("main", d.get("base"));
        assertEquals("issue-12-order-cancel-api", d.get("head"));
        assertEquals("Order cancel API 주문 취소", d.get("title"));
        String body = (String) d.get("body");
        assertTrue(body.contains("- [x] 구현") && body.contains("`A.java`") && body.contains("Closes #12"), body);
        assertFalse(body.contains("## 목표"), "Issue 본문은 다시 쓰지 않음");

        assertThrows(IllegalArgumentException.class, () -> w.openPr(id, "t", body, "", true), "커밋 안 한 변경이 있으면 메시지가 필요");
        WorkspaceRunner.NeedsConfirm ask = assertThrows(WorkspaceRunner.NeedsConfirm.class, () -> w.openPr(id, "주문 취소", body, "feat: 주문 취소", false));
        assertTrue(ask.getMessage().contains("main 대상 PR") && ask.getMessage().contains("병합은 하지 않아요"), ask.getMessage());
        Path bare = tmp.resolve("origin.git");
        assertFalse(Git.run(bare, "rev-parse", "--verify", "-q", "refs/heads/issue-12-order-cancel-api").ok(), "확인 전에는 푸시 안 함");
        assertTrue(hub.prs.isEmpty());

        Map<String, Object> v = w.openPr(id, "주문 취소", body, "feat: 주문 취소", true);
        assertEquals("https://github.com/acme/shop/pull/7", v.get("prUrl"));
        assertTrue(Git.run(bare, "rev-parse", "--verify", "-q", "refs/heads/issue-12-order-cancel-api").ok(), "세션 브랜치를 푸시");
        assertEquals(1, hub.prs.size());
        assertEquals("main", hub.prs.get(0)[0]);
        assertEquals("issue-12-order-cancel-api", hub.prs.get(0)[1]);
        assertEquals("class A {}", new String(Files.readAllBytes(repo.resolve("A.java")), "UTF-8").trim(), "원래 브랜치에는 합치지 않음");
        assertThrows(IllegalArgumentException.class, () -> w.openPr(id, "", "", "", true), "올릴 새 커밋이 없으면 거절");

        agent.outcomes.add("write:B.java");
        w.send(id, "B도 고쳐줘");
        await(id, "complete");
        w.openPr(id, "", "", "fix: B", true);
        assertEquals(1, hub.prs.size(), "이미 PR이 있으면 푸시만 해서 반영");
        assertEquals(Git.runOrThrow(Paths.get((String) w.poll(id, 0).get("worktree")), "rev-parse", "HEAD").out,
                Git.runOrThrow(bare, "rev-parse", "refs/heads/issue-12-order-cancel-api").out);
    }

    @Test
    void gh_로그인이_없으면_푸시하고_PR_링크를_돌려준다() throws Exception {
        Path repo = githubRepo();
        FakeHub hub = new FakeHub();
        hub.login = false;
        String id = issueSession(repo, hub);
        agent.outcomes.add("write:A.java");
        w.start(id, true);
        await(id, "complete");
        Map<String, Object> v = w.openPr(id, "주문 취소", "Closes #12", "feat: 주문 취소", true);
        assertEquals(null, v.get("prUrl"));
        String link = (String) v.get("link");
        assertTrue(link.startsWith("https://github.com/acme/shop/compare/main...issue-12-order-cancel-api?expand=1&title="), link);
        assertTrue(link.contains("Closes+%2312"), link);
        assertTrue(hub.prs.isEmpty());
    }

    @Test
    void GitHub가_아닌_저장소에서는_PR을_올리지_않는다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:A.java");
        w.start(a, true);
        await(a, "complete");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> w.openPr(a, "t", "b", "m", true));
        assertTrue(e.getMessage().contains("GitHub"), e.getMessage());
        assertEquals("issue-7", WorkspaceRunner.issueBranch(7, "주문 취소"), "영문이 없으면 번호만");
    }
}
