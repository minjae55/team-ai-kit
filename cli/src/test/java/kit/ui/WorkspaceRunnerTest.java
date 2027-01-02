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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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

        final List<List<String>> allows = Collections.synchronizedList(new ArrayList<List<String>>());
        final List<String> models = Collections.synchronizedList(new ArrayList<String>());
        final List<String> perms = Collections.synchronizedList(new ArrayList<String>());
        volatile boolean hold;   // true 면 실행이 끝나지 않고 기다린다 (실행 중에 무언가를 바꾸는 시험)

        public synchronized String start(String tool, String dir, String prompt, String sessionId, String permission, List<String> allow, String model) {
            models.add(model);
            perms.add(permission);
            allows.add(allow);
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
            } else if ("hang".equals(r[0]) || hold) {
                done = false;
            } else if (r[0].startsWith("title:")) {   // AI가 답 끝에 태스크 제목을 남긴 경우
                Map<String, Object> res = event("result", "고쳤어요.\nKIT-TITLE: " + r[0].substring(6));
                res.put("ok", true);
                ev.add(res);
            } else if (r[0].startsWith("ask:")) {   // AI가 답 끝에 질문을 남긴 경우
                Map<String, Object> res = event("result", "두 가지 방법이 있어요.\nKIT-ASK: " + r[0].substring(4));
                res.put("ok", true);
                ev.add(res);
            } else if ("fail".equals(r[0])) {
                ev.add(event("error", "답을 받지 못했어요"));
            } else if ("perm".equals(r[0]) || "perm-answered".equals(r[0])) {   // 실행 중에 권한을 묻는 경우: 답할 때까지 끝나지 않는다
                Map<String, Object> q = event("perm", "명령 실행: npm run lint");
                q.put("req", "req-1");
                q.put("always", "npm run lint");
                ev.add(q);
                done = false;
                if (answers.containsKey(runId)) {
                    Map<String, Object> d = event("permdone", "허용했어요");
                    d.put("req", "req-1");
                    d.put("ok", !"deny".equals(answers.get(runId)));
                    ev.add(d);
                    Map<String, Object> res = event("result", "린트 통과");
                    res.put("ok", true);
                    ev.add(res);
                    done = true;
                }
            } else if ("usage".equals(r[0])) {   // 사용량 한도: Claude가 is_error 결과에 한도 문구를 준다
                Map<String, Object> res = event("result", "You've hit your 5-hour limit · resets 1:20pm (Asia/Seoul)");
                res.put("ok", false);
                res.put("limit", "You've hit your 5-hour limit · resets 1:20pm (Asia/Seoul)");
                ev.add(res);
            } else if ("limit".equals(r[0])) {
                ev.add(event("error", "Claude AI usage limit reached|1767088800"));
            } else {
                ev.add(event("text", "했어요"));
                Map<String, Object> res = event("result", "denyneed".equals(r[0]) ? "검사는 못 돌렸어요.\nKIT-NEED: 테스트를 돌려 고친 것을 확인하려면" : "했어요");
                res.put("ok", true);
                if ("denycmd".equals(r[0]) || "denyneed".equals(r[0])) {   // Claude가 Bash 명령을 막은 경우: 허용할 수 있는 규칙이 함께 온다
                    ev.add(0, event("tool", "명령 실행: kit notices | head -5"));
                    ev.add(1, event("denied", "권한이 없어 막았어요: Bash"));
                    res.put("denials", Arrays.asList("명령 실행: kit notices | head -5"));
                    res.put("rules", Arrays.asList("Bash(kit notices)", "Bash(head -5)"));
                } else {
                    res.put("denials", "deny".equals(r[0]) ? Arrays.asList("파일 수정: A.java") : new ArrayList<String>());
                }
                res.put("cost", 0.25);
                ev.add(res);
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("events", new ArrayList<Map<String, Object>>(ev.subList(Math.min(from, ev.size()), ev.size())));
            out.put("next", ev.size());
            out.put("done", done);
            out.put("sessionId", "11111111-aaaa");
            return out;
        }

        public boolean stop(String runId) {
            runs.get(runId)[1] = "yes";
            return true;
        }

        final Map<String, String> answers = new ConcurrentHashMap<String, String>();
        final List<String> allowAllCalls = Collections.synchronizedList(new ArrayList<String>());

        public List<String> answer(String runId, String req, String decision) {
            if (!"req-1".equals(req) || answers.containsKey(runId)) {
                throw new IllegalArgumentException("이미 답한 질문이에요");
            }
            answers.put(runId, decision);
            return "always".equals(decision) ? Arrays.asList("Bash(npm run lint)") : new ArrayList<String>();
        }

        public void allowAll(String runId, boolean on) {
            allowAllCalls.add(runId + ":" + on);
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
    void 끝난_단계마다_걸린_시간을_남기고_실행_중일_때만_시작_시각을_준다() throws Exception {
        String id = session("end", "read", 0, "분석", "구현");
        assertNull(w.poll(id, 0).get("runStart"), "실행 전에는 시작 시각이 없다");
        w.start(id, false);
        assertEquals("waiting", await(id, "waiting"));
        assertEquals(2, ((java.util.List<?>) w.poll(id, 0).get("stepMs")).size(), "단계 두 개 시간");
        assertNull(w.poll(id, 0).get("runStart"), "멈춘 뒤에는 시작 시각이 없다");
    }

    @Test
    void 태스크는_만들면_바로_시작하고_끝나면_검토_필요가_된다() throws Exception {
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "정렬 버그", "최신순이 시간을 안 봐요", "claude").get("config")).id;
        assertEquals("idle", await(id, "idle"));
        assertEquals(1, agent.calls());
        assertTrue(agent.prompts.get(0).startsWith("정렬 버그\n") && agent.prompts.get(0).contains("최신순이 시간을 안 봐요")
                && agent.prompts.get(0).contains("KIT-ASK"), agent.prompts.get(0));
        assertEquals(false, w.poll(id, 0).get("reviewed"), "끝나면 사람이 확인할 차례");
        assertEquals("했어요", ((Map<?, ?>) w.poll(id, 0).get("summary")).get("answer"));
        w.reviewed(id);
        assertEquals(true, w.poll(id, 0).get("reviewed"));
    }

    @Test
    void 태스크를_만들_때_고른_모델로_실행한다() throws Exception {
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "", "구조 알려줘", "claude", "claude-haiku-5-5").get("config")).id;
        assertEquals("idle", await(id, "idle"));
        assertEquals("claude-haiku-5-5", agent.models.get(0));
        assertThrows(IllegalArgumentException.class, () -> w.task(tmp.toString(), "", "x", "claude", "--dangerous"), "옵션처럼 보이는 모델 이름은 막는다");
    }

    @Test
    void 프로젝트를_고르지_않으면_일반_폴더에서_일한다() throws Exception {
        w.generalDir = tmp.resolve("kit").resolve("general");
        String id = ((WorkspaceRunner.Config) w.task("", "", "메일 초안 써줘", "claude").get("config")).id;
        assertEquals("idle", await(id, "idle"));
        assertEquals(w.generalDir.toString(), ((WorkspaceRunner.Config) w.poll(id, 0).get("config")).workingDirectory);
        assertTrue(Files.isDirectory(w.generalDir));
    }

    @Test
    void 보관하면_기록과_대화를_남긴_채_실행을_막고_꺼내면_같은_대화로_잇는다() throws Exception {
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "질문", "", "claude").get("config")).id;
        assertEquals("idle", await(id, "idle"));
        int events = ((List<?>) w.poll(id, 0).get("events")).size();

        w.archive(id, false);
        assertTrue(w.poll(id, 0).get("archivedAt") != null);
        assertThrows(IllegalArgumentException.class, () -> w.send(id, "이어서"), "보관한 채로는 실행하지 않는다");
        assertEquals(1, agent.calls());

        WorkspaceRunner again = newRunner();   // 화면을 다시 켜도 보관 상태가 남는다
        assertTrue(again.poll(id, 0).get("archivedAt") != null);
        assertTrue(((List<?>) again.poll(id, 0).get("events")).size() > events, "기록은 지우지 않고 덧붙인다");

        w.unarchive(id);
        assertNull(w.poll(id, 0).get("archivedAt"));
        w.send(id, "이어서");
        assertEquals("idle", await(id, "idle"));
        assertEquals("11111111-aaaa", agent.sessions.get(1), "꺼낸 뒤에도 같은 대화를 이어 간다");
    }

    @Test
    void 보관한_세션은_개수_제한에서_빠지고_꺼낼_때는_자리를_확인한다() throws Exception {
        String first = (String) ((WorkspaceRunner.Config) w.create(tmp.toString()).get("config")).id;
        w.archive(first, false);
        for (int i = 0; i < WorkspaceRunner.MAX_SESSIONS; i++) {
            w.create(tmp.toString());
        }
        IllegalArgumentException full = assertThrows(IllegalArgumentException.class, () -> w.create(tmp.toString()));
        assertTrue(full.getMessage().contains("보관함은 세지 않아요"), "보관하면 자리가 생긴다는 걸 알려 준다: " + full.getMessage());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> w.unarchive(first));
        assertTrue(e.getMessage().contains("꺼낼 수 없어요"), e.getMessage());
    }

    @Test
    void 실행_중에는_보관하지_않는다() throws Exception {
        agent.outcomes.add("hang");
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "긴 작업", "", "claude").get("config")).id;
        assertThrows(IllegalArgumentException.class, () -> w.archive(id, false));
        w.stop(id);
    }

    @Test
    void AI가_KIT_ASK로_물으면_승인_대기로_멈추고_답하면_같은_대화로_잇는다() throws Exception {
        agent.outcomes.add("ask:새 상태를 만들까요?");
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "결제 실패 처리", "", "claude").get("config")).id;
        assertEquals("waiting", await(id, "waiting"));
        assertEquals("새 상태를 만들까요?", w.poll(id, 0).get("askText"));
        assertFalse(String.valueOf(((Map<?, ?>) w.poll(id, 0).get("summary")).get("answer")).contains("KIT-ASK"), "질문 줄은 답에서 뺀다");
        w.send(id, "기존 CANCELLED를 써 주세요");
        assertEquals("idle", await(id, "idle"));
        assertEquals(2, agent.calls());
        assertTrue(agent.prompts.get(1).startsWith("기존 CANCELLED를 써 주세요"), agent.prompts.get(1));
        assertEquals("11111111-aaaa", agent.sessions.get(1), "같은 대화를 이어 간다");
        assertNull(w.poll(id, 0).get("askText"));
    }

    @Test
    void 태스크에서_명령이_막히면_이유_한_문장으로_묻고_예면_모두_허용해_잇는다() throws Exception {
        agent.outcomes.add("denyneed");
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "테스트 확인", "", "claude").get("config")).id;
        assertEquals("waiting", await(id, "waiting"));
        assertEquals("테스트를 돌려 고친 것을 확인하려면 권한이 필요해요. 승인할까요?", w.poll(id, 0).get("askText"));
        assertEquals(true, w.poll(id, 0).get("askPerm"));
        assertEquals("검사는 못 돌렸어요.", ((Map<?, ?>) w.poll(id, 0).get("summary")).get("answer"), "KIT-NEED 줄은 답에서 뺀다");

        w.allowAll(id);
        assertEquals("idle", await(id, "idle"));
        assertEquals(2, agent.calls());
        assertEquals(Arrays.asList("Bash(kit notices)", "Bash(head -5)"), agent.allows.get(1), "막힌 명령을 한 번에 모두 연다");
        assertEquals("11111111-aaaa", agent.sessions.get(1), "같은 대화를 이어 간다");
        assertEquals(false, w.poll(id, 0).get("askPerm"));
    }

    @Test
    void 실행_중에_모두_허용으로_바꿨으면_그전에_막힌_명령을_묻지_않고_이어_간다() throws Exception {
        agent.hold = true;
        agent.outcomes.add("denycmd");
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "테스트 확인", "", "claude").get("config")).id;
        assertEquals("running", await(id, "running"));
        w.setPermission(id, "all");
        agent.hold = false;
        assertEquals("idle", await(id, "idle"));
        assertEquals(2, agent.calls(), "묻지 않고 한 번 더 실행해 이어 간다");
        assertEquals("all", agent.perms.get(1));
        assertEquals(false, w.poll(id, 0).get("askPerm"));
    }

    @Test
    void 대화에_나온_파일은_태스크_폴더_안의_문서_그림만_연다() throws Exception {
        Path proj = Files.createDirectories(tmp.resolve("proj"));
        Files.write(proj.resolve("mock.html"), "<p>시안</p>".getBytes("UTF-8"));
        Files.write(proj.resolve(".env"), "DB_PASSWORD=x".getBytes("UTF-8"));   // kit-allow: 막아야 하는 비밀 파일 시험용 가짜 값
        Files.write(proj.resolve("run.sh"), "echo".getBytes("UTF-8"));
        Path out = Files.createDirectories(tmp.resolve("other"));
        Files.write(out.resolve("x.html"), "x".getBytes("UTF-8"));
        agent.outcomes.add("ok");
        String id = ((WorkspaceRunner.Config) w.task(proj.toString(), "시안", "", "claude").get("config")).id;
        await(id, "idle");
        assertEquals(proj.resolve("mock.html").toRealPath(), w.viewFile(id, proj.resolve("mock.html").toString()));
        assertEquals(proj.resolve("mock.html").toRealPath(), w.viewFile(id, "mock.html"), "상대 경로는 작업 폴더 기준");
        assertThrows(IllegalArgumentException.class, () -> w.viewFile(id, proj.resolve(".env").toString()), "비밀값 파일");
        assertThrows(IllegalArgumentException.class, () -> w.viewFile(id, "run.sh"), "문서·그림이 아닌 파일");
        assertThrows(IllegalArgumentException.class, () -> w.viewFile(id, out.resolve("x.html").toString()), "태스크 폴더 밖");
        assertThrows(IllegalArgumentException.class, () -> w.viewFile(id, "../other/x.html"), "../ 로 밖에 나가기");
        assertEquals("text/html; charset=utf-8", WorkspaceRunner.viewMime(proj.resolve("mock.html")));
    }

    @Test
    void 권한_질문에_아니오면_허용하지_않고_검토_필요로_멈춘다() throws Exception {
        agent.outcomes.add("denycmd");
        String id = ((WorkspaceRunner.Config) w.task(tmp.toString(), "테스트 확인", "", "claude").get("config")).id;
        assertEquals("waiting", await(id, "waiting"));
        assertEquals("작업을 이어 가려면 명령 2개를 실행할 권한이 필요해요. 승인할까요?", w.poll(id, 0).get("askText"), "AI가 이유를 안 쓰면 기본 문장");
        w.denyPerm(id);
        assertEquals("idle", await(id, "idle"));
        assertEquals(1, agent.calls(), "다시 실행하지 않는다");
        assertEquals(false, w.poll(id, 0).get("reviewed"));
        assertTrue(((List<?>) w.poll(id, 0).get("allow")).isEmpty());
    }

    @Test
    void 단계_실행_중_질문도_승인_대기가_되고_승인하면_다음_단계로_간다() throws Exception {
        agent.outcomes.add("ask:인덱스를 추가해도 될까요?");
        String id = session("none", "read", 0, "분석", "구현");
        w.start(id, false);
        assertEquals("waiting", await(id, "waiting"));
        assertEquals(1, agent.calls());
        w.approve(id);
        assertEquals("complete", await(id, "complete"));
        assertEquals(2, agent.calls());
        assertEquals(false, w.poll(id, 0).get("reviewed"));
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
    void 단계가_끝나면_바꾼_파일_테스트_비용_막힌_작업을_한_줄로_남긴다() {
        List<Map<String, Object>> evs = new ArrayList<Map<String, Object>>();
        evs.add(FakeAgent.event("tool", "파일 수정: C:\\p\\src\\Order.java"));
        evs.add(FakeAgent.event("tool", "파일 수정: /p/src/OrderTest.java"));
        evs.add(FakeAgent.event("tool", "파일 수정: C:\\p\\src\\Order.java"));
        evs.add(FakeAgent.event("tool", "명령 실행: ./gradlew test"));
        evs.add(FakeAgent.event("denied", "FAILED: OrderTest > 취소"));
        evs.add(FakeAgent.event("tool", "명령 실행: ./gradlew test --tests OrderTest"));
        evs.add(FakeAgent.event("text", "고쳤어요"));
        Map<String, Object> res = FakeAgent.event("result", "");
        res.put("cost", 0.1234);
        res.put("denials", Arrays.asList("명령 실행: curl x"));
        Map<String, Object> m = WorkspaceRunner.summarize(evs, res);
        assertEquals("요약 · AI 로그: 바꾼 파일 2개 (Order.java, OrderTest.java) · 테스트 2번 · 마지막 통과로 보임 · $0.123 · 막힌 작업 1개", m.get("text"));
        assertEquals("요약 · AI 로그: 바꾼 파일 2개 (Order.java, OrderTest.java) · 테스트 2번 · 마지막 통과로 보임 · git 확인: 이 단계 변경 1개 · 2분 5초 · $0.123 · 막힌 작업 1개",
                WorkspaceRunner.withVerify(WorkspaceRunner.summarize(evs, res), Arrays.asList("src/Order.java"), "step", 125_000).get("text"), "시스템이 확인한 것은 따로 표시");
        assertEquals(2, m.get("tests"));
        assertEquals(true, m.get("testOk"));

        evs.remove(evs.size() - 1);
        evs.add(FakeAgent.event("tool", "명령 실패(코드 1): 1 test failed"));
        Map<String, Object> codex = FakeAgent.event("result", "");
        codex.put("tokens", 12345L);
        assertEquals("요약 · AI 로그: 바꾼 파일 2개 (Order.java, OrderTest.java) · 테스트 2번 · 마지막 실패로 보임 · 토큰 12,345",
                WorkspaceRunner.summarize(evs, codex).get("text"));
        assertEquals("요약 · AI 로그: 바꾼 파일 없음 · 테스트 안 돌림", WorkspaceRunner.summarize(new ArrayList<Map<String, Object>>(), null).get("text"));
    }

    @Test
    void 권한에_막혀_돌지_않은_테스트는_실패로_세지_않는다() {
        List<Map<String, Object>> evs = new ArrayList<Map<String, Object>>();
        evs.add(FakeAgent.event("tool", "명령 실행: cd cli && ./gradlew test"));
        evs.add(FakeAgent.event("denied", "권한이 없어 막았어요: Bash (위에서 권한 단계를 올리면 허용돼요)"));
        Map<String, Object> m = WorkspaceRunner.summarize(evs, null);
        assertEquals("요약 · AI 로그: 바꾼 파일 없음 · 테스트 못 돌림(권한에 막힘)", m.get("text"));
        assertEquals(0, m.get("tests"));
        assertEquals(1, m.get("testBlocked"));
    }

    @Test
    void 질문의_고를_답과_끝낸_뒤_이어서_할_말을_버튼으로_넘긴다() {
        Map<String, Object> ask = FakeAgent.event("result", "고쳤어요.\nKIT-ASK: 재고 복구를 언제 할까요? | 결제 실패 즉시 | 5분마다 배치로");
        assertEquals("재고 복구를 언제 할까요?", WorkspaceRunner.askOf(ask));
        assertEquals(Arrays.asList("결제 실패 즉시", "5분마다 배치로"), WorkspaceRunner.repliesOf(ask));
        Map<String, Object> done = FakeAgent.event("result", "고쳤어요.\nKIT-NEXT: 테스트도 추가해줘 | 커밋 메시지 써줘");
        assertEquals(Arrays.asList("테스트도 추가해줘", "커밋 메시지 써줘"), WorkspaceRunner.repliesOf(done));
        assertEquals("고쳤어요.", WorkspaceRunner.answerOf(done), "KIT-NEXT 줄은 답에서 뺀다");
        assertTrue(WorkspaceRunner.repliesOf(FakeAgent.event("result", "KIT-ASK: 이대로 할까요?")).isEmpty());
    }

    @Test
    void 긴_답도_자르지_않고_보여_준다() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            b.append("줄 ").append(i).append('\n');
        }
        Map<String, Object> res = FakeAgent.event("result", b + "KIT-ASK: 이대로 할까요?");
        String a = WorkspaceRunner.answerOf(res);
        assertTrue(a.endsWith("줄 399") && !a.contains("KIT-ASK"), "답이 잘리지 않고 질문 줄만 빠짐");
    }

    @Test
    void 막힌_명령은_제안된_것만_이_세션에서_허용하고_그_단계를_다시_한다() throws Exception {
        String id = session("none", "read", 0, "a", "b");
        agent.outcomes.add("denycmd");
        w.start(id, false);
        assertEquals("waiting", await(id, "waiting"));
        @SuppressWarnings("unchecked")
        Map<String, Object> sum = (Map<String, Object>) w.poll(id, 0).get("summary");
        assertEquals(Arrays.asList("Bash(kit notices)", "Bash(head -5)"), sum.get("rules"));
        assertTrue(String.valueOf(sum.get("text")).contains("막힌 작업 1개"), String.valueOf(sum.get("text")));
        assertTrue(w.poll(id, 0).get("events").toString().contains("kind=summary"), "요약이 로그에도 남는다");

        assertThrows(IllegalArgumentException.class, () -> w.allow(id, "Bash(rm -rf /)"), "제안하지 않은 규칙은 거부");
        assertThrows(IllegalArgumentException.class, () -> w.allow(id, "Bash(git status)"), "제안하지 않은 규칙은 거부");
        w.allow(id, "Bash(kit notices)");
        assertEquals("complete", await(id, "complete"));
        assertEquals(3, agent.calls(), "막힌 단계 a를 다시 하고 b까지");
        assertTrue(agent.prompts.get(1).contains("1단계 \"a\"만 진행") && agent.prompts.get(1).contains("허용했어요: kit notices"), agent.prompts.get(1));
        assertEquals(Arrays.asList("Bash(kit notices)"), agent.allows.get(1), "다시 할 때 허용한 규칙을 넘긴다");
        assertEquals(Arrays.asList("Bash(kit notices)"), agent.allows.get(2), "다음 단계에도 계속 적용");
        assertEquals(Arrays.asList("Bash(kit notices)"), w.poll(id, 0).get("allow"));
        assertEquals(Arrays.asList("Bash(kit notices)"), newRunner().poll(id, 0).get("allow"), "화면을 다시 켜도 남는다");
    }

    @Test
    void 단계마다_AI_도구와_권한을_따로_쓰고_새_도구에는_앞_단계_결과를_넘긴다() throws Exception {
        String id = session("none", "read", 0, "설계", "구현", "리뷰");
        WorkspaceRunner.Config c = (WorkspaceRunner.Config) w.poll(id, 0).get("config");
        c.model = "opus";
        c.steps.get(1).agent = "codex";
        c.steps.get(1).permission = "edit";
        c.steps.get(2).agent = "claude";   // 세션 도구와 같으면 비워서 저장
        w.save(id, c);
        assertEquals("", ((WorkspaceRunner.Config) w.poll(id, 0).get("config")).steps.get(2).agent);
        assertThrows(WorkspaceRunner.NeedsConfirm.class, () -> w.start(id, false), "한 단계라도 수정 권한이면 승인 없이 시작 전에 확인");
        w.start(id, true);
        assertEquals("complete", await(id, "complete"));
        assertEquals(Arrays.asList("claude", "codex", "claude"), agent.tools);
        assertEquals(Arrays.asList("read", "edit", "read"), agent.perms);
        assertEquals(Arrays.asList("opus", "opus", "opus"), agent.models);
        assertEquals(Arrays.asList("null", "null", "11111111-aaaa"), agent.sessions, "Codex는 새 대화, 3단계 Claude는 1단계 대화를 잇는다");
        assertTrue(agent.prompts.get(1).contains("앞 단계 결과") && agent.prompts.get(1).contains("1단계 \"설계\" (Claude Code): 했어요"), agent.prompts.get(1));
        assertFalse(agent.prompts.get(2).contains("앞 단계 결과"), "대화를 잇는 도구에는 다시 넣지 않는다");

        WorkspaceRunner.Config bad = (WorkspaceRunner.Config) w.poll(id, 0).get("config");
        bad.steps.get(0).permission = "root";
        assertThrows(IllegalArgumentException.class, () -> w.save(id, bad));
        bad.steps.get(0).permission = "";
        bad.model = "opus; rm -rf";
        assertThrows(IllegalArgumentException.class, () -> w.save(id, bad), "모델 이름 검사");
    }

    @Test
    void 입력창에서_고른_모델을_저장하고_다음_실행부터_쓴다() throws Exception {
        String id = session("none", "read", 0, "설계");
        w.setModel(id, " claude-opus-5-6 ");
        assertEquals("claude-opus-5-6", ((WorkspaceRunner.Config) w.poll(id, 0).get("config")).model);
        w.start(id, false);
        assertEquals("complete", await(id, "complete"));
        assertEquals(Collections.singletonList("claude-opus-5-6"), agent.models);
        w.setModel(id, "");
        assertEquals("", ((WorkspaceRunner.Config) w.poll(id, 0).get("config")).model, "비우면 도구의 기본 모델");
        assertThrows(IllegalArgumentException.class, () -> w.setModel(id, "opus & calc"));
        assertThrows(IllegalArgumentException.class, () -> w.setModel(id, "--dangerously-skip-permissions"), "옵션으로 읽힐 이름");
    }

    @Test
    void 사용량_제한으로_실패하면_정한_시각에_그_단계를_자동으로_다시_한다() throws Exception {
        String id = session("none", "read", 0, "a", "b");
        agent.outcomes.addAll(Arrays.asList("ok", "limit"));
        w.start(id, false);
        assertEquals("failed", await(id, "failed"));
        Map<String, Object> v = w.poll(id, 0);
        Long at = (Long) v.get("retryAt");
        assertTrue(at != null && at > System.currentTimeMillis() + 9 * 60_000L, "10분 뒤: " + at);
        assertTrue(String.valueOf(v.get("current")).startsWith("자동 재개 예정"), String.valueOf(v.get("current")));
        w.tickRetries(System.currentTimeMillis());
        assertEquals(2, agent.calls(), "시각 전에는 다시 하지 않는다");
        w.tickRetries(at + 1);
        assertEquals("complete", await(id, "complete"));
        assertEquals(3, agent.calls());
        assertTrue(agent.prompts.get(2).contains("2단계 \"b\"만 진행"), "실패한 단계부터");
        assertNull(w.poll(id, 0).get("retryAt"));

        String other = session("none", "read", 0, "a");
        agent.outcomes.add("fail");
        w.start(other, false);
        assertEquals("failed", await(other, "failed"));
        assertNull(w.poll(other, 0).get("retryAt"), "사용량·연결 문제가 아니면 자동으로 다시 하지 않는다");
    }

    @Test
    void worktree는_단계마다_체크포인트를_남기고_되돌리면_다음_단계부터_새_대화로() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "A 고치기", "B 만들기");
        agent.outcomes.addAll(Arrays.asList("write:A.java", "write:B.java"));
        w.start(a, true);
        assertEquals("complete", await(a, "complete"));
        Path wt = Paths.get(agent.dirs.get(0));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cps = (List<Map<String, Object>>) w.poll(a, 0).get("checkpoints");
        assertEquals(Arrays.asList(0, 1, 2), cps.stream().map(x -> ((Number) x.get("step")).intValue()).collect(java.util.stream.Collectors.toList()));
        assertEquals(Arrays.asList("B.java"), cps.get(2).get("files"));
        @SuppressWarnings("unchecked")
        Map<String, Object> sum = (Map<String, Object>) w.poll(a, 0).get("summary");
        assertTrue(String.valueOf(sum.get("text")).contains("git 확인: 이 단계 변경 1개"), String.valueOf(sum.get("text")));

        Files.write(wt.resolve("tmp.txt"), "x".getBytes("UTF-8"));
        assertThrows(WorkspaceRunner.NeedsConfirm.class, () -> w.restore(a, 1, false));
        assertThrows(IllegalArgumentException.class, () -> w.restore(a, 5, true), "없는 체크포인트");
        w.restore(a, 1, true);
        assertFalse(Files.exists(wt.resolve("B.java")), "2단계 뒤 변경은 지움");
        assertFalse(Files.exists(wt.resolve("tmp.txt")), "커밋 안 한 것도 지움");
        assertTrue(new String(Files.readAllBytes(wt.resolve("A.java")), "UTF-8").contains("// run1"), "1단계 결과는 남김");
        assertEquals("", Git.runOrThrow(repo, "status", "--porcelain").out, "원래 폴더는 그대로");
        assertEquals("stopped", w.poll(a, 0).get("status"));
        assertEquals(1, w.poll(a, 0).get("done"));

        w.start(a, true);
        assertEquals("complete", await(a, "complete"));
        assertTrue(agent.prompts.get(2).contains("2단계 \"B 만들기\"만 진행") && agent.prompts.get(2).contains("앞 단계 결과"), agent.prompts.get(2));
        assertEquals("null", agent.sessions.get(2), "되돌린 뒤에는 새 대화");
        assertThrows(IllegalArgumentException.class, () -> w.restore(sessionIn(tmp.toString(), "shared", "read", "", "x"), 0, true), "worktree가 아니면 거절");
    }

    @Test
    void 실행_중_권한_질문을_보드에_띄우고_항상_허용하면_이_태스크에서_기억한다() throws Exception {
        agent.outcomes.add("perm");
        String id = (String) ((WorkspaceRunner.Config) w.task(tmp.toString(), "린트", "린트 돌려 줘", "claude").get("config")).id;
        Map<String, Object> v = null;
        for (int i = 0; i < 200; i++) {
            v = w.poll(id, 0);
            if (v.get("permWait") != null) {
                break;
            }
            Thread.sleep(10);
        }
        assertEquals("running", v.get("status"));
        @SuppressWarnings("unchecked")
        Map<String, Object> pw = (Map<String, Object>) v.get("permWait");
        assertNotNull(pw, "답을 기다리는 질문이 화면에 나온다");
        assertEquals("req-1", pw.get("req"));
        assertTrue(agent.prompts.get(0).contains("화면이 그 자리에서 사람에게 허용할지 묻고") && !agent.prompts.get(0).contains("KIT-NEED"),
                "Claude에는 KIT-NEED 대신 실행 중에 묻는다고 알려 준다: " + agent.prompts.get(0));
        assertThrows(IllegalArgumentException.class, () -> w.permit(id, "req-1", "maybe"));
        w.permit(id, "req-1", "always");
        assertEquals("idle", await(id, "idle"));
        Map<String, Object> after = w.poll(id, 0);
        assertNull(after.get("permWait"));
        assertEquals(Arrays.asList("Bash(npm run lint)"), after.get("allow"), "항상 허용한 명령은 다음 실행부터 허용 목록에 들어간다");
        assertThrows(IllegalArgumentException.class, () -> w.permit(id, "req-1", "allow"), "끝난 실행에는 답할 수 없다");
    }

    @Test
    void 권한_모드를_바꾸고_실행_중_모두_허용은_바로_적용한다() throws Exception {
        agent.outcomes.add("hang");
        String id = (String) ((WorkspaceRunner.Config) w.task(tmp.toString(), "오래", "오래 걸리는 일", "claude").get("config")).id;
        assertThrows(IllegalArgumentException.class, () -> w.setPermission(id, "root"));
        for (int i = 0; i < 200 && !"running".equals(w.poll(id, 0).get("status")); i++) {
            Thread.sleep(10);
        }
        w.setPermission(id, "all");
        assertEquals("all", ((WorkspaceRunner.Config) w.poll(id, 0).get("config")).permission);
        assertEquals(1, agent.allowAllCalls.size(), "실행 중인 Claude에 바로 알린다");
        assertTrue(agent.allowAllCalls.get(0).endsWith(":true"));
    }

    @Test
    void 사용량_한도에_걸리면_완료가_아니라_한도_대기로_두고_이어_하기로_잇는다() throws Exception {
        agent.outcomes.add("usage");
        String id = (String) ((WorkspaceRunner.Config) w.task(tmp.toString(), "큰 일", "큰 일 해 줘", "claude").get("config")).id;
        for (int i = 0; i < 200 && w.poll(id, 0).get("limit") == null; i++) {
            Thread.sleep(10);
        }
        Map<String, Object> v = w.poll(id, 0);
        assertNotNull(v.get("limit"), "한도에 걸린 것을 화면이 알 수 있다");
        assertTrue(String.valueOf(v.get("events")).contains("1:20pm에 풀려요"), String.valueOf(v.get("events")));
        assertEquals("1:20pm에 풀려요. ", WorkspaceRunner.limitWhen("You've hit your 5-hour limit · resets 1:20pm (Asia/Seoul)"));
        w.resumeLimit(id);
        assertEquals("idle", await(id, "idle"));
        assertNull(w.poll(id, 0).get("limit"), "다시 실행하면 한도 표시는 지운다");
        assertTrue(agent.prompts.get(1).contains("사용량 한도로 중간에 멈췄어요"), agent.prompts.get(1));
        assertThrows(IllegalArgumentException.class, () -> w.resumeLimit(id), "한도로 멈춘 태스크만");
    }

    @Test
    void 한도_문구에서_풀리는_시각을_뽑는다() {
        long noon = java.time.ZonedDateTime.of(2026, 12, 31, 12, 0, 0, 0, java.time.ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli();
        String msg = "You've hit your 5-hour limit · resets 1:20pm (Asia/Seoul) · out of usage credits";
        assertEquals(noon + 80 * 60_000L, WorkspaceRunner.limitResetAt(msg, noon));
        assertEquals(noon + 80 * 60_000L + 86_400_000L, WorkspaceRunner.limitResetAt(msg, noon + 2 * 3_600_000L), "지난 시각이면 다음 날");
        assertEquals(1767088800_000L, WorkspaceRunner.limitResetAt("Claude AI usage limit reached|1767088800", 1767088000_000L));
        assertNull(WorkspaceRunner.limitResetAt("Claude AI usage limit reached|1767088800", 1767089000_000L), "지난 시각");
        assertNull(WorkspaceRunner.limitResetAt("usage limit", noon), "시각이 없으면 모른다");
    }

    @Test
    void 사용량_한도가_풀리는_시각에_멈춘_곳부터_자동으로_이어_한다() throws Exception {
        agent.outcomes.add("usage");
        String id = (String) ((WorkspaceRunner.Config) w.task(tmp.toString(), "큰 일", "큰 일 해 줘", "claude").get("config")).id;
        for (int i = 0; i < 200 && w.poll(id, 0).get("limit") == null; i++) {
            Thread.sleep(10);
        }
        Long at = (Long) w.poll(id, 0).get("retryAt");
        assertNotNull(at, "풀리는 시각에 자동 재개를 건다");
        w.tickRetries(at - 1);
        assertEquals(1, agent.calls(), "시각 전에는 다시 하지 않는다");
        w.tickRetries(at + 1);
        assertEquals("idle", await(id, "idle"));
        assertEquals(2, agent.calls());
        assertNull(w.poll(id, 0).get("limit"));
        assertNull(w.poll(id, 0).get("retryAt"));
        assertTrue(agent.prompts.get(1).contains("사용량 한도로 중간에 멈췄어요"), agent.prompts.get(1));
    }

    @Test
    void 한도로_멈추면_다른_도구_모델의_새_대화로_인계해_이어_간다() throws Exception {
        agent.outcomes.add("usage");
        String id = (String) ((WorkspaceRunner.Config) w.task(tmp.toString(), "결제 버그", "환불이 두 번 돼요", "claude").get("config")).id;
        for (int i = 0; i < 500 && w.poll(id, 0).get("limit") == null; i++) {
            Thread.sleep(10);
        }
        assertNotNull(w.poll(id, 0).get("limit"));
        assertThrows(IllegalArgumentException.class, () -> w.resumeWith(id, "chatgpt", ""), "모르는 도구");
        assertThrows(IllegalArgumentException.class, () -> w.resumeWith(id, "codex", "x & del"), "명령으로 읽힐 모델 이름");
        w.resumeWith(id, "codex", "gpt-6-luna");
        assertEquals("idle", await(id, "idle"));
        assertEquals(2, agent.calls());
        assertEquals("codex", agent.tools.get(1));
        assertEquals("gpt-6-luna", agent.models.get(1));
        assertEquals("null", agent.sessions.get(1), "같은 대화를 잇지 않고 새 대화로");
        String p = agent.prompts.get(1);
        assertTrue(p.startsWith("[이어 하기]") && p.contains("결제 버그") && p.contains("환불이 두 번 돼요"), "태스크를 인계: " + p);
        assertFalse(p.contains("hit your"), "한도 문구는 인계에 넣지 않는다: " + p);
        assertTrue(p.length() < 8000, "Claude 지시 길이 제한 안");
        WorkspaceRunner.Config c = (WorkspaceRunner.Config) w.poll(id, 0).get("config");
        assertEquals("codex", c.agent, "다음 실행도 고른 도구로");
        assertEquals("gpt-6-luna", c.model);
        assertNull(w.poll(id, 0).get("limit"));
        assertThrows(IllegalArgumentException.class, () -> w.resumeWith(id, "claude", ""), "한도로 멈춘 태스크만");
    }

    @Test
    void 예전_버전이_한도를_놓친_세션은_다시_켤_때_한도_대기로_되살린다() throws Exception {
        String id = (String) ((WorkspaceRunner.Config) w.create(tmp.toString()).get("config")).id;
        WorkspaceStore store = new WorkspaceStore(tmp.resolve("ws"));
        WorkspaceRunner.State st = store.loadState(id);
        st.status = "stopped";
        Map<String, Object> me = new java.util.LinkedHashMap<String, Object>();
        me.put("kind", "me");
        me.put("text", "해 줘");
        Map<String, Object> res = new java.util.LinkedHashMap<String, Object>();
        res.put("kind", "result");
        res.put("text", "You've hit your 5-hour limit · resets 1:20pm (Asia/Seoul)");
        Map<String, Object> sum = new java.util.LinkedHashMap<String, Object>();
        sum.put("kind", "summary");
        sum.put("text", "요약");
        st.events.addAll(Arrays.asList(me, res, sum));
        store.save(store.loadConfig(id), st);
        Map<String, Object> v = newRunner().poll(id, 0);
        assertNotNull(v.get("limit"), "보드에서 시작 전이 아니라 한도 대기로");
        assertNull(v.get("retryAt"), "풀리는 시각이 지났을 수 있어 자동으로 돌리지 않는다");
    }

    @Test
    void 템플릿으로_저장하고_내것과_팀것으로_새_세션을_만든다() throws Exception {
        String id = session("custom", "edit", 2, "분석", "구현");
        w.saveTemplate(id, "결제 점검");
        Path f = tmp.resolve("ws").resolve("templates").resolve("결제 점검.json");
        String json = new String(Files.readAllBytes(f), "UTF-8");
        assertTrue(json.contains("\"workingDirectory\" : \".\"") && !json.contains(tmp.toString().replace("\\", "\\\\")) && !json.contains("\"id\" : \"ws-"), "폴더·id는 넣지 않는다: " + json);
        Path team = Files.createDirectories(tmp.resolve("team"));
        Files.write(team.resolve("팀 리뷰.json"), json.getBytes("UTF-8"));
        w.teamTemplateDirs.add(team);
        List<Map<String, Object>> list = w.templates();
        assertEquals(Arrays.asList("결제 점검:mine", "팀 리뷰:team"), list.stream().map(x -> x.get("name") + ":" + x.get("source")).collect(java.util.stream.Collectors.toList()));
        assertEquals(2, list.get(0).get("steps"));

        Path dir = Files.createDirectories(tmp.resolve("other-proj"));
        Map<String, Object> made = w.useTemplate("팀 리뷰", "team", dir.toString());
        WorkspaceRunner.Config c = (WorkspaceRunner.Config) made.get("config");
        assertEquals(dir.toString(), c.workingDirectory);
        assertEquals("ready", made.get("status"), "만들기만 하고 실행하지 않는다");
        assertEquals("edit", c.permission);
        assertTrue(c.steps.get(1).requiresApproval);
        for (String bad : Arrays.asList("", "../x", "a/b", ".hidden")) {
            assertThrows(IllegalArgumentException.class, () -> w.saveTemplate(id, bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> w.useTemplate("없음", "mine", dir.toString()));
        w.deleteTemplate("결제 점검");
        assertFalse(Files.exists(f));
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
    void 답_없이_실패한_지시는_완료로_보이지_않는다() throws Exception {
        String id = (String) ((WorkspaceRunner.Config) w.create(tmp.toString()).get("config")).id;
        agent.outcomes.add("fail");
        w.send(id, "구조 알려줘");
        assertEquals("failed", await(id, "failed"), "첫 지시가 실패하면 완료 칸으로 가지 않는다");
        assertNull(w.poll(id, 0).get("summary"), "빈 답 카드를 남기지 않는다");

        w.send(id, "다시");
        assertEquals("idle", await(id, "idle"));
        Object ok = w.poll(id, 0).get("summary");
        agent.outcomes.add("fail");
        w.send(id, "하나 더");
        assertEquals("idle", await(id, "idle"));
        assertEquals(ok, w.poll(id, 0).get("summary"), "앞 답은 그대로 두고 실패만 알린다");
    }

    @Test
    void 붙여_넣은_이미지는_파일로_저장하고_AI가_열_경로를_지시에_붙인다() throws Exception {
        String id = (String) ((WorkspaceRunner.Config) w.create(tmp.toString()).get("config")).id;
        w.attachDir = tmp.resolve("attach");
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0};
        String url = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png);
        w.send(id, "", "[\"" + url + "\"]");
        assertEquals("idle", await(id, "idle"));
        String p = agent.prompts.get(0);
        assertTrue(p.startsWith("붙인 이미지를 봐 주세요\n\n[첨부 이미지]"), "글 없이 이미지만 보내도 된다: " + p);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\n- (\\S+\\.png)").matcher(p);
        assertTrue(m.find(), p);
        assertTrue(java.util.Arrays.equals(png, Files.readAllBytes(Paths.get(m.group(1)))), "붙인 그대로 저장");
        assertTrue(Paths.get(m.group(1)).startsWith(tmp.resolve("attach")));

        String gifAsPng = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString("<svg onload=x>".getBytes("UTF-8"));
        assertThrows(IllegalArgumentException.class, () -> w.send(id, "x", "[\"" + gifAsPng + "\"]"), "형식 표기가 아니라 내용으로 이미지인지 본다");
        assertThrows(IllegalArgumentException.class, () -> w.send(id, "x", "[\"data:text/html;base64,AAAA\"]"));
        StringBuilder six = new StringBuilder("[");
        for (int i = 0; i < 6; i++) {
            six.append(i == 0 ? "" : ",").append('"').append(url).append('"');
        }
        assertThrows(IllegalArgumentException.class, () -> w.send(id, "x", six.append("]").toString()), "한 번에 5장까지");
        assertEquals(1, agent.calls(), "거절한 요청은 실행하지 않는다");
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
        c.permission = "root";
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
        assertEquals("", Git.runOrThrow(wt, "status", "--porcelain").out, "단계가 끝나면 체크포인트로 커밋돼 있다");
        Files.write(wt.resolve("D.java"), "class D {}\n".getBytes("UTF-8"));   // 단계 밖에서 생긴 새 파일
        assertThrows(IllegalArgumentException.class, () -> w.cleanup(a), "새 파일이 있으면 지우지 않는다");
        assertTrue(Files.exists(wt.resolve("D.java")));

        Git.runOrThrow(wt, "add", "D.java");
        Git.runOrThrow(wt, "-c", "user.email=t@example.com", "-c", "user.name=t", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "c");
        w.cleanup(a);
        assertFalse(Files.exists(wt));
        assertTrue(Git.run(repo, "rev-parse", "--verify", "--quiet", "refs/heads/kit/" + a).ok(), "브랜치는 남는다");
        w.delete(a);
    }

    @Test
    void 보관하면서_worktree를_정리하면_폴더만_지우고_변경이_남았으면_보관하지_않는다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:C.java");
        w.start(a, true);
        await(a, "complete");
        Path wt = Paths.get(agent.dirs.get(0));

        Files.write(wt.resolve("D.java"), "class D {}\n".getBytes("UTF-8"));
        assertThrows(IllegalArgumentException.class, () -> w.archive(a, true), "커밋 안 한 변경이 있으면 멈춘다");
        assertNull(w.poll(a, 0).get("archivedAt"), "보관도 하지 않는다");

        Files.delete(wt.resolve("D.java"));
        w.archive(a, true);
        assertFalse(Files.exists(wt));
        assertTrue(w.poll(a, 0).get("archivedAt") != null);
        assertTrue(Git.run(repo, "rev-parse", "--verify", "--quiet", "refs/heads/kit/" + a).ok(), "브랜치는 남는다");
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
        Files.write(Paths.get(agent.dirs.get(0)).resolve("Extra.java"), "class Extra {}\n".getBytes("UTF-8"));   // 단계 밖에서 생긴 새 파일
        Map<String, Object> c = w.changes(a);
        assertEquals("main", c.get("target"));
        assertEquals(Boolean.TRUE, c.get("uncommitted"));
        List<Map<String, Object>> files = (List<Map<String, Object>>) c.get("files");
        assertEquals(3, files.size(), String.valueOf(files));
        assertEquals("A.java", files.get(0).get("path"));
        assertEquals("modified", files.get(0).get("kind"));
        assertEquals("New.java", files.get(1).get("path"), "체크포인트로 커밋된 새 파일도 base 이후 변경으로 보인다");
        assertEquals("Extra.java", files.get(2).get("path"));
        assertEquals("new", files.get(2).get("kind"));
        String diff = (String) c.get("diff");
        assertTrue(diff.contains("-class A {}") && diff.contains("+// run1") && diff.contains("New.java") && diff.contains("새 파일 Extra.java"), diff);
        assertThrows(IllegalArgumentException.class, () -> w.changes(sessionIn(tmp.toString(), "shared", "read", "", "x")), "worktree가 아니면 거절");
    }

    @Test
    void 합치기는_확인을_받고_커밋한_뒤_원래_브랜치에_합친다() throws Exception {
        Path repo = repo();
        String a = sessionIn(repo.toString(), "worktree", "edit", "", "고치기");
        agent.outcomes.add("write:A.java");
        w.start(a, true);
        await(a, "complete");
        Path wt = Paths.get(agent.dirs.get(0));
        assertTrue(Git.runOrThrow(wt, "log", "--format=%s", "-1").out.startsWith("kit 체크포인트: 단계 1"), "단계마다 세션 브랜치에 체크포인트");
        Files.write(wt.resolve("Note.md"), "메모\n".getBytes("UTF-8"));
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

        assertEquals(Boolean.FALSE, d.get("uncommitted"), "단계 체크포인트가 세션 브랜치에 커밋해 둔다");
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
