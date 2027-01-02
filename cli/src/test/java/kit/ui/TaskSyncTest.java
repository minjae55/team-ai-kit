package kit.ui;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 자동 제목과 PC 간 태스크 동기화. PC 두 대를 WorkspaceRunner 두 개와 메모리 팀 브랜치로 흉내 낸다 */
class TaskSyncTest {

    @TempDir Path tmp;
    Path repoA, repoB;
    FakeRemote remote;
    WorkspaceRunnerTest.FakeAgent agentA, agentB;
    WorkspaceRunner a, b;
    boolean enabled = true;

    /** 같은 origin 의 kit-team 브랜치: 두 PC가 같은 파일을 본다 */
    static final class FakeRemote implements TaskSync.Remote {
        final Map<String, String> files = Collections.synchronizedMap(new TreeMap<String, String>());
        int puts;

        public boolean fetch(Path repo) {
            return !files.isEmpty();
        }

        public List<String> list(Path repo, String prefix) {
            List<String> out = new ArrayList<String>();
            for (String k : new ArrayList<String>(files.keySet())) {
                if (k.startsWith(prefix)) {
                    out.add(k);
                }
            }
            return out;
        }

        public String read(Path repo, String path) {
            return files.get(path);
        }

        public void put(Path repo, Map<String, String> f, String message) {
            puts++;
            files.putAll(f);
        }
    }

    WorkspaceRunner pc(String name, Path repo, WorkspaceRunnerTest.FakeAgent agent) {
        WorkspaceRunner w = new WorkspaceRunner(new WorkspaceStore(tmp.resolve("ws-" + name)), agent);
        w.pollMillis = 5;
        final Path root = repo;
        w.sync = new TaskSync(remote, "pc-" + name, "노트북" + name, () -> enabled ? Collections.singletonList(root) : Collections.<Path>emptyList(),
                r -> "me", d -> Paths.get(d).startsWith(root) ? root : null);
        return w;
    }

    @BeforeEach
    void setUp() throws Exception {
        repoA = Files.createDirectories(tmp.resolve("a/shop"));
        repoB = Files.createDirectories(tmp.resolve("b/shop"));
        remote = new FakeRemote();
        agentA = new WorkspaceRunnerTest.FakeAgent();
        agentB = new WorkspaceRunnerTest.FakeAgent();
        a = pc("A", repoA, agentA);
        b = pc("B", repoB, agentB);
    }

    static String await(WorkspaceRunner w, String id, String... statuses) throws Exception {
        String now = "";
        for (int i = 0; i < 400; i++) {
            Map<String, Object> v = w.poll(id, 0);
            now = (String) v.get("status");
            for (String st : statuses) {
                if (st.equals(now) && !"running".equals(now)) {
                    return now;
                }
                if (st.equals(now)) {
                    return now;
                }
            }
            Thread.sleep(10);
        }
        return now;
    }

    static WorkspaceRunner.Config config(WorkspaceRunner w, String id) {
        return (WorkspaceRunner.Config) w.poll(id, 0).get("config");
    }

    static String newTask(WorkspaceRunner w, Path dir, String goal) throws Exception {
        return ((WorkspaceRunner.Config) w.task(dir.toString(), "", goal, "claude").get("config")).id;
    }

    void pullB() {
        b.syncPull();
    }

    void pullA() {
        a.syncPull();
    }

    // ---- 자동 제목 ----

    @Test
    void 본문만_적으면_첫_줄을_임시_제목으로_쓰고_AI가_정한_제목으로_바꾼다() throws Exception {
        enabled = false;
        agentA.outcomes.add("title:최신순 정렬 시간 누락 수정");
        String id = newTask(a, repoA, "- 최신순 정렬이 시간을 안 봐요\n날짜만 비교하고 있어요");
        assertTrue(agentA.prompts.get(0).startsWith("최신순 정렬이 시간을 안 봐요\n"), "임시 제목(목록 기호 뺌)이 대화 첫 줄: " + agentA.prompts.get(0));
        assertTrue(agentA.prompts.get(0).contains("KIT-TITLE:"), "제목을 정해 달라고 한다");
        await(a, id, "idle");
        Thread.sleep(50);
        WorkspaceRunner.Config c = config(a, id);
        assertEquals("최신순 정렬 시간 누락 수정", c.task);
        assertFalse(c.titleAuto);
        @SuppressWarnings("unchecked")
        Map<String, Object> sum = (Map<String, Object>) a.poll(id, 0).get("summary");
        assertFalse(String.valueOf(sum.get("answer")).contains("KIT-TITLE"), "제목 줄은 답에서 뺀다: " + sum.get("answer"));
    }

    @Test
    void 사람이_고친_제목은_AI_제목으로_덮어쓰지_않는다() throws Exception {
        enabled = false;
        String id = newTask(a, repoA, "결제 실패 때 재고를 되돌려 주세요");
        await(a, id, "idle");
        Thread.sleep(50);
        assertEquals("결제 실패 때 재고를 되돌려 주세요", config(a, id).task, "AI가 제목을 안 주면 임시 제목 그대로");
        assertTrue(config(a, id).titleAuto);
        a.rename(id, "재고 복구");
        assertFalse(config(a, id).titleAuto);
        agentA.outcomes.add("title:AI가 지은 제목");
        a.send(id, "테스트도 추가해 주세요");
        await(a, id, "idle");
        Thread.sleep(50);
        assertEquals("재고 복구", config(a, id).task);
        assertFalse(agentA.prompts.get(1).contains("KIT-TITLE"), "이어 하는 지시에는 제목 규칙을 붙이지 않는다");
    }

    @Test
    void 제목도_본문도_없으면_만들지_않는다() {
        enabled = false;
        assertThrows(IllegalArgumentException.class, () -> a.task(repoA.toString(), " ", " ", "claude"));
        assertTrue(a.list().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> a.rename("ws-nope-0000", "x"));
    }

    @Test
    void 임시_제목은_목록_기호만_빼고_숫자로_시작하는_말은_남긴다() {
        assertEquals("2FA 붙이기", WorkspaceRunner.draftTitle("2FA 붙이기"));
        assertEquals("로그인 고치기", WorkspaceRunner.draftTitle("\n\n1. 로그인 고치기"));
        assertEquals(40, WorkspaceRunner.draftTitle("가나다라마바사아자차카타파하가나다라마바사아자차카타파하가나다라마바사아자차카타파하").length());
        assertEquals("새 태스크", WorkspaceRunner.draftTitle("   "));
    }

    // ---- 동기화 ----

    @Test
    void 다른_PC에서_만든_태스크가_같은_ID로_보이고_경로는_그_PC의_저장소로_잡는다() throws Exception {
        agentA.outcomes.add("title:정렬 버그");
        String id = newTask(a, repoA, "최신순이 시간을 안 봐요");
        await(a, id, "idle");
        Thread.sleep(50);
        a.sync.flush();
        assertTrue(remote.files.containsKey("tasks/me/" + id + ".json"), remote.files.keySet().toString());

        pullB();
        WorkspaceRunner.Config c = config(b, id);
        assertEquals("정렬 버그", c.task);
        assertEquals(repoB.toString(), c.workingDirectory, "PC마다 다른 경로");
        @SuppressWarnings("unchecked")
        Map<String, Object> rm = (Map<String, Object>) b.poll(id, 0).get("remote");
        assertEquals("노트북A", rm.get("from"));
        assertNotNull(b.poll(id, 0).get("summary"), "한 일이 있는 태스크로 보인다 (시작 전이 아님)");

        int before = remote.puts;
        b.sync.flush();
        assertEquals(before, remote.puts, "받은 것을 그대로 되돌려 올리지 않는다");
        pullB();
        assertEquals(1, b.list().size(), "다시 받아도 하나");
    }

    @Test
    void 다른_PC에서_이어_하면_앞_대화를_인계_글로_넘겨_새_대화로_시작한다() throws Exception {
        String id = newTask(a, repoA, "장바구니 합계가 틀려요");
        await(a, id, "idle");
        Thread.sleep(50);
        a.sync.flush();
        pullB();
        b.send(id, "할인도 반영해 주세요");
        await(b, id, "idle");
        Thread.sleep(50);
        String p = agentB.prompts.get(0);
        assertTrue(p.contains("다른 PC에서 하던 일"), p);
        assertTrue(p.contains("장바구니 합계가 틀려요"), "앞 지시가 인계에 들어간다");
        assertTrue(p.contains("## 이번 지시\n할인도 반영해 주세요"), p);
        assertEquals("null", agentB.sessions.get(0), "새 대화");

        b.send(id, "고마워요");
        await(b, id, "idle");
        assertFalse(agentB.prompts.get(1).contains("다른 PC에서 하던 일"), "인계는 한 번만");
    }

    @Test
    void 제목을_고치면_다른_PC에도_반영되고_보관과_삭제도_따라간다() throws Exception {
        String id = newTask(a, repoA, "로그인 오류");
        await(a, id, "idle");
        Thread.sleep(50);
        a.sync.flush();
        pullB();
        Thread.sleep(5);
        b.rename(id, "소셜 로그인 오류");
        b.sync.flush();
        pullA();
        assertEquals("소셜 로그인 오류", config(a, id).task);

        Thread.sleep(5);
        a.delete(id);
        a.sync.flush();
        pullB();
        assertNotNull(b.poll(id, 0).get("archivedAt"), "다른 PC에서 지우면 여기서는 보관함으로");
    }

    @Test
    @SuppressWarnings("unchecked")
    void 다른_PC에서_AI가_물은_질문과_예상_답이_여기서도_바로_답할_수_있게_보인다() throws Exception {
        agentA.outcomes.add("ask:재고 복구를 언제 할까요? | 결제 실패 즉시 | 5분마다 배치로");
        String id = newTask(a, repoA, "재고 복구");
        assertEquals("waiting", await(a, id, "waiting"));
        Thread.sleep(50);
        a.sync.flush();
        pullB();
        Map<String, Object> v = b.poll(id, 0);
        assertEquals("waiting", v.get("status"), "여기서도 내 차례");
        assertEquals("재고 복구를 언제 할까요?", v.get("askText"));
        assertEquals(java.util.Arrays.asList("결제 실패 즉시", "5분마다 배치로"), ((Map<String, Object>) v.get("summary")).get("replies"));

        b.send(id, "결제 실패 즉시");
        await(b, id, "idle");
        Thread.sleep(50);
        assertTrue(agentB.prompts.get(0).contains("결제 실패 즉시"), "답이 대화로 이어진다");
        b.sync.flush();
        pullA();
        assertEquals("idle", a.poll(id, 0).get("status"), "다른 PC에서 답하면 원래 PC의 질문도 풀린다");
        assertEquals(Boolean.FALSE, a.poll(id, 0).get("reviewed"), "결과 확인 대기도 따라간다");
    }

    @Test
    void 옛_버전이_올린_레코드는_질문_상태를_건드리지_않는다() throws Exception {
        agentA.outcomes.add("ask:이대로 할까요?");
        String id = newTask(a, repoA, "옛 버전");
        assertEquals("waiting", await(a, id, "waiting"));
        TaskSync.Rec r = a.record(a.get(id));
        r.ask = null;
        r.replies = null;
        r.review = null;
        r.at = System.currentTimeMillis() + 1000;
        a.applyRemote(repoA, r);
        assertEquals("waiting", a.poll(id, 0).get("status"));
    }

    @Test
    void 다른_PC에서_실행_중이면_여기서_지시하지_못하게_막는다() throws Exception {
        String id = newTask(a, repoA, "큰 리팩터링");
        await(a, id, "idle");
        Thread.sleep(50);
        a.sync.flush();
        pullB();
        agentA.outcomes.add("hang");
        Thread.sleep(5);
        a.send(id, "계속해 주세요");
        assertEquals("running", a.poll(id, 0).get("status"));
        a.sync.flush();
        pullB();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> b.send(id, "나도 할래요"));
        assertTrue(e.getMessage().contains("노트북A"), e.getMessage());
        a.stop(id);
        await(a, id, "idle");
        Thread.sleep(50);   // 멈춘 실행이 저장을 마칠 때까지 (임시 폴더 지우기 전에)
    }

    @Test
    void 비밀값이_보이는_태스크는_올리지_않는다() throws Exception {
        StringBuilder tok = new StringBuilder("gh" + "p_");
        for (int i = 0; i < 36; i++) {
            tok.append('a');
        }
        String id = newTask(a, repoA, "이 토큰으로 배포해 주세요 " + tok);
        await(a, id, "idle");
        Thread.sleep(50);
        a.sync.flush();
        assertFalse(remote.files.containsKey("tasks/me/" + id + ".json"));
        assertTrue(a.sync.lastError.contains("GitHub 토큰"), a.sync.lastError);
        assertFalse(a.sync.lastError.contains(tok.toString()), "값은 보여 주지 않는다");
    }

    @Test
    void 동기화를_안_켠_프로젝트는_올리지도_받지도_않는다() throws Exception {
        enabled = false;
        a.sync.forgetRepos();
        String id = newTask(a, repoA, "혼자 볼 일");
        await(a, id, "idle");
        Thread.sleep(50);
        a.sync.flush();
        assertEquals(0, remote.puts);
        pullB();
        assertTrue(b.list().isEmpty());
    }

    @Test
    void 못_올린_채_화면을_다시_켜면_받은_뒤_마저_올리고_그대로인_것은_또_올리지_않는다() throws Exception {
        enabled = false;
        a.sync.forgetRepos();
        String id = newTask(a, repoA, "예전부터 있던 일");
        await(a, id, "idle");
        Thread.sleep(50);
        assertEquals(0, remote.puts);
        enabled = true;
        WorkspaceRunner again = pc("A", repoA, agentA);   // 같은 PC에서 화면을 다시 켰다
        again.syncPull();
        again.sync.flush();
        assertTrue(remote.files.containsKey("tasks/me/" + id + ".json"), remote.files.keySet().toString());

        int puts = remote.puts;
        WorkspaceRunner third = pc("A", repoA, agentA);
        third.syncPull();
        third.sync.flush();
        assertEquals(puts, remote.puts, "브랜치와 같으면 다시 올리지 않는다");
    }

    @Test
    void 비밀값_검사는_흔한_모양을_잡고_보통_글은_넘긴다() {
        assertEquals("API 키", TaskSync.secretIn("key sk-" + "abcdefghijklmnopqrstuvwxyz"));
        assertEquals("비밀번호·토큰 설정", TaskSync.secretIn("DB password=" + "hunter2hunter2"));
        assertNull(TaskSync.secretIn("비밀번호 검사 로직을 고쳐 주세요. token 만료 시간은 30분"));
    }
}
