package kit;

import kit.core.Owners;
import kit.core.TeamBranch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 팀 협업 기능: kit-team 공유 브랜치, 공유 동의, 담당 표. 가짜 원격 저장소 하나와 팀원 복제본 둘로 시험한다 */
class TeamCollabTest {

    @TempDir Path tmp;
    Path home;
    Path remote;
    Path a;   // 나
    Path b;   // 팀원 민수
    ByteArrayOutputStream captured;
    PrintStream realOut;

    @BeforeEach
    void setUp() throws Exception {
        home = Files.createDirectories(tmp.resolve("home"));
        remote = tmp.resolve("remote.git");
        run(tmp, "init", "-q", "--bare", "-b", "main", remote.toString());
        a = tmp.resolve("a");
        run(tmp, "clone", "-q", remote.toString(), a.toString());
        run(a, "config", "user.name", "나");
        run(a, "config", "user.email", "me@example.com");
        write(a.resolve("src/order/OrderService.java"), "class OrderService {}\n");
        write(a.resolve("src/product/Product.java"), "class Product {}\n");
        write(a.resolve("AGENTS.md"), "# shop\n\n## 담당\n기능 폴더: `src/`\n\n| 경로 | 내용 | 담당 |\n|---|---|---|\n"
                + "| `order/` | 주문 | 민수 |\n| `product/` | 상품 | (이름) |\n\n## 팀 규칙\n- 예외를 삼키지 않는다\n");
        run(a, "add", "-A");
        run(a, "commit", "-qm", "init");
        run(a, "push", "-q", "origin", "HEAD:main");
        run(a, "remote", "set-head", "origin", "main");
        b = tmp.resolve("b");
        run(tmp, "clone", "-q", remote.toString(), b.toString());
        run(b, "config", "user.name", "민수");
        run(b, "config", "user.email", "minsu@example.com");

        realOut = System.out;
        captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, "UTF-8"));
    }

    @AfterEach
    void tearDown() {
        System.setOut(realOut);
    }

    int kit(String... args) {
        String[] all = new String[args.length + 4];
        all[0] = "--home";
        all[1] = home.toString();
        all[2] = "--repo";
        all[3] = remote.toString();
        System.arraycopy(args, 0, all, 4, args.length);
        return Main.run(all);
    }

    String output() {
        return new String(captured.toByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    void 담당_표에서_파일의_담당자를_찾고_안_채운_칸은_없음으로_본다() {
        Owners o = Owners.read(a);
        assertEquals("민수", o.of("src/order/OrderService.java"));
        assertEquals("민수", o.of("order/OrderService.java"), "기능 폴더 기준 경로도");
        assertNull(o.of("src/product/Product.java"), "(이름)은 아직 담당자 없음");
        assertNull(o.of("README.md"));
        assertTrue(Owners.fromText("# x\n## 구성\n| `a/` | | 민수 |\n").isEmpty(), "담당 절 밖의 표는 안 봄");
    }

    @Test
    void 팀_브랜치는_작업_폴더와_브랜치를_건드리지_않고_팀원끼리_주고받는다() throws Exception {
        write(a.resolve("src/order/OrderService.java"), "class OrderService { int wip; }\n");   // 하다 만 변경
        String before = run(a, "status", "--porcelain");
        String branch = run(a, "rev-parse", "--abbrev-ref", "HEAD");

        Map<String, String> mine = new LinkedHashMap<String, String>();
        mine.put("stats/2026-W52/나.json", "{\"reviews\":1}\n");
        new TeamBranch(a).put(mine, "나: 주간 숫자");
        Map<String, String> theirs = new LinkedHashMap<String, String>();
        theirs.put("stats/2026-W52/민수.json", "{\"reviews\":2}\n");
        new TeamBranch(b).put(theirs, "민수: 주간 숫자");   // b 는 a 가 올린 것을 모르고 시작: 받아서 그 위에 얹어야 함

        TeamBranch t = new TeamBranch(a);
        assertTrue(t.fetch());
        assertEquals(Arrays.asList("stats/2026-W52/나.json", "stats/2026-W52/민수.json"), t.list("stats/"));
        assertEquals("{\"reviews\":2}\n", t.read("stats/2026-W52/민수.json"));
        assertEquals(before, run(a, "status", "--porcelain"), "커밋 안 한 변경은 그대로");
        assertEquals(branch, run(a, "rev-parse", "--abbrev-ref", "HEAD"), "브랜치도 그대로");
        assertFalse(run(a, "branch", "--list").contains(TeamBranch.BRANCH), "로컬 브랜치를 만들지 않음");
        assertFalse(run(a, "log", "--oneline", "main").contains("주간 숫자"), "작업 브랜치 기록에 섞이지 않음");
    }

    @Test
    void 공유는_프로젝트마다_켜고_끈다() throws Exception {
        assertEquals(0, kit("share", "--project", a.toString()));
        assertTrue(output().contains("꺼짐"), output());
        captured.reset();
        assertEquals(0, kit("share", "on", "--what", "stats", "--project", a.toString()));
        assertTrue(output().contains("켰어요") && output().contains("stats") && output().contains("이름: 나"), output());
        captured.reset();
        assertEquals(0, kit("share", "status", "--project", b.toString()));
        assertTrue(output().contains("꺼짐"), "다른 복제본(프로젝트)은 따로: " + output());
        captured.reset();
        assertEquals(1, kit("share", "on", "--what", "secrets", "--project", a.toString()));
        captured.reset();
        assertEquals(0, kit("share", "off", "--project", a.toString()));
        captured.reset();
        assertEquals(0, kit("share", "--project", a.toString()));
        assertTrue(output().contains("꺼짐"), output());
    }

    @Test
    void 작업_충돌_알림에_담당자를_붙이고_기록을_남긴다() throws Exception {
        run(b, "checkout", "-qb", "feat/payment");
        write(b.resolve("src/order/OrderService.java"), "class OrderService { int paid; }\n");
        run(b, "commit", "-qam", "결제");
        run(b, "push", "-q", "origin", "feat/payment");
        new TeamBranch(b).put(java.util.Collections.singletonMap("stats/x/민수.json", "{}\n"), "민수");   // 팀 브랜치는 충돌 대상이 아님
        run(a, "fetch", "-q", "origin");

        write(a.resolve("src/order/OrderService.java"), "class OrderService { int status; }\n");
        captured.reset();
        assertEquals(0, kit("conflicts", "--no-fetch", "--project", a.toString()));
        assertTrue(output().contains("`OrderService.java` 민수(feat/payment,") && output().contains("(담당: 민수)"), output());
        assertFalse(output().contains(TeamBranch.BRANCH), output());
        List<String> log = Files.readAllLines(home.resolve(".kit/conflicts.log"), StandardCharsets.UTF_8);
        assertEquals(1, log.size());
        assertTrue(log.get(0).endsWith("\ta\t1"), log.get(0));
    }

    @Test
    void 푸시_훅은_팀_브랜치_푸시를_리뷰하지_않는다() throws Exception {
        String head = run(a, "rev-parse", "HEAD");
        java.io.InputStream in = System.in;
        try {
            System.setIn(new java.io.ByteArrayInputStream(("refs/heads/kit-team " + head + " refs/heads/kit-team 0000000000000000000000000000000000000000\n")
                    .getBytes(StandardCharsets.UTF_8)));
            assertEquals(0, kit("review", "--from-hook", "--dry-run", "--project", a.toString()));
        } finally {
            System.setIn(in);
        }
        assertFalse(Files.exists(home.resolve(".kit/reviews/review.log")), "리뷰를 띄우지 않음");
    }

    @Test
    void 저녁에는_오늘_커밋이_있고_메모가_없을_때만_하루_한_번_묻는다() throws Exception {
        commitAt(a, "src/order/OrderService.java", "class OrderService { int a; }\n", "feat: 주문 취소", "2026-12-22T10:00:00");
        commitAt(a, "src/order/OrderService.java", "class OrderService { int b; }\n", "fix: 취소 때 재고 복구 누락", "2026-12-22T15:00:00");
        captured.reset();
        assertEquals(0, kit("note", "--evening", "--project", a.toString(), "--today", "2026-12-22"));
        assertTrue(output().contains("하루 마무리 제안") && output().contains("커밋 2개"), output());
        assertTrue(output().contains("fix 커밋 1개") && output().contains("troubleshoot-log"), "fix 커밋은 트러블슈팅 기록도: " + output());
        captured.reset();
        assertEquals(0, kit("note", "--evening", "--project", a.toString(), "--today", "2026-12-22"));
        assertEquals("", output().trim(), "하루 한 번만");
        captured.reset();
        assertEquals(0, kit("note", "--evening", "--project", a.toString(), "--today", "2026-12-21"));
        assertEquals("", output().trim(), "커밋 없는 날은 묻지 않음");
    }

    @Test
    void 대답_없이_지나간_날은_다음_날_아침에_git_초안을_만들고_스크럼에_올린다() throws Exception {
        commitAt(a, "src/order/OrderService.java", "class OrderService { int a; }\n", "feat: 주문 취소", "2026-12-22T10:00:00");
        write(a.resolve("src/order/OrderService.java"), "class OrderService { int wip; }\n");   // 하다 만 변경
        captured.reset();
        assertEquals(0, kit("note", "--morning", "--project", a.toString(), "--today", "2026-12-23"));
        assertTrue(output().contains("마무리 메모 없이 지나간 날(2026-12-22") && output().contains("feat: 주문 취소")
                && output().contains("src/order/OrderService.java") && output().contains("kit note --accept 2026-12-22"), output());
        captured.reset();
        assertEquals(0, kit("note", "--morning", "--project", a.toString(), "--today", "2026-12-23"));
        assertEquals("", output().trim(), "한 번만");

        assertEquals(0, kit("note", "--accept", "2026-12-22", "--project", a.toString()));
        assertTrue(Files.exists(home.resolve(".kit/notes/a/2026-12-22.md")));
        captured.reset();
        assertEquals(1, kit("note", "--share", "--project", a.toString(), "--today", "2026-12-23"));
        assertTrue(output().contains("스크럼 공유가 꺼져"), "동의 전에는 안 올림: " + output());
        assertEquals(0, kit("share", "on", "--project", a.toString()));
        captured.reset();
        assertEquals(0, kit("note", "--share", "--plan", "재고 복구 테스트", "--project", a.toString(), "--today", "2026-12-23"));
        assertTrue(output().contains("- 한 일(2026-12-22): feat: 주문 취소") && output().contains("- 오늘 할 일: 재고 복구 테스트"), output());

        captured.reset();
        assertEquals(0, kit("scrum", "--project", b.toString(), "--day", "2026-12-23"));
        assertTrue(output().contains("# 팀 스크럼 2026-12-23") && output().contains("## 나") && output().contains("재고 복구 테스트"), "팀원 복제본에서 봄: " + output());
    }

    @Test
    void 팀_효과_리포트는_숫자만_올리고_팀원_표로_합친다() throws Exception {
        Path kitDir = Files.createDirectories(home.resolve(".kit/reviews"));
        write(kitDir.resolve("review.log"), "12-22 10:00:00 a abc1234 리뷰 끝: 문제 2건 → x.md\n12-22 11:00:00 other abc1234 리뷰 끝: 문제 5건 → y.md\n"
                + "12-10 11:00:00 a abc1234 리뷰 끝: 문제 9건 → old.md\n");
        write(home.resolve(".kit/conflicts.log"), "2026-12-22 10:00\ta\t1\n");
        write(home.resolve(".kit/rules.log"), "2026-12-23 09:00\ta\t예외를 삼키지 않는다\n");
        write(home.resolve(".kit/usage.jsonl"), "{\"time\":\"2026-12-22T01:00:00Z\",\"tool\":\"claude\",\"skill\":\"debugging\",\"project\":\""
                + a.toString().replace("\\", "\\\\") + "\"}\n{\"time\":\"2026-12-22T01:00:00Z\",\"tool\":\"claude\",\"skill\":\"debugging\",\"project\":\"/elsewhere\"}\n");

        captured.reset();
        assertEquals(0, kit("report", "--share", "--dry-run", "--project", a.toString(), "--today", "2026-12-23"));
        String preview = output();
        assertTrue(preview.contains("stats/2026-W52/나.json") && preview.contains("\"reviews\" : 1") && preview.contains("\"review_issues\" : 2")
                && preview.contains("\"conflicts\" : 1") && preview.contains("\"rules\" : 1") && preview.contains("\"skills\" : 1"), preview);
        assertFalse(preview.contains("예외를 삼키지") || preview.contains("x.md"), "규칙 문장·파일 경로는 안 올라감: " + preview);
        captured.reset();
        assertEquals(1, kit("report", "--share", "--project", a.toString(), "--today", "2026-12-23"));
        assertEquals(0, kit("share", "on", "--project", a.toString()));
        captured.reset();
        assertEquals(0, kit("report", "--share", "--project", a.toString(), "--today", "2026-12-23"));

        Path otherHome = tmp.resolve("home2");
        captured.reset();
        assertEquals(0, Main.run(new String[]{"--home", otherHome.toString(), "--repo", remote.toString(), "report", "--project", b.toString(), "--today", "2026-12-23"}));
        String t = output();
        assertTrue(t.contains("## 2026-W52 (이번 주)") && t.contains("| 나 | 1 | 2 | 1 | 1 | 1 | 0 | 0 |"), t);
        assertTrue(t.contains("| 민수 (나, 안 올림) |") && t.contains("**합계**"), t);
        assertTrue(t.contains("내 숫자는 아직 안 올렸어요"), t);
    }

    @Test
    void 공유를_켜면_세션을_열_때_하루_한_번_올리고_주_한_번_팀_요약을_알린다() throws Exception {
        assertEquals(0, kit("share", "on", "--project", a.toString()));
        captured.reset();
        assertEquals(0, kit("report", "--auto", "--project", a.toString(), "--today", "2026-12-23"));
        assertEquals("", output().trim(), "지난주 숫자가 없으면 조용히");
        TeamBranch t = new TeamBranch(b);
        assertTrue(t.fetch());
        assertEquals(Arrays.asList("stats/2026-W52/나.json"), t.list("stats/"));

        captured.reset();
        assertEquals(0, kit("report", "--auto", "--project", a.toString(), "--today", "2026-12-28"));   // 다음 주 월요일
        assertTrue(output().contains("[팀 AI 키트] 지난주(2026-W52) 팀 1명: 자동 리뷰 0번"), output());
        captured.reset();
        assertEquals(0, kit("report", "--auto", "--project", a.toString(), "--today", "2026-12-29"));
        assertEquals("", output().trim(), "주 한 번만");
    }

    @Test
    void PR_자동_리뷰_워크플로를_만들고_덮어쓰지_않는다() throws Exception {
        captured.reset();
        assertEquals(0, kit("init", "--ci", "--dir", a.toString()));
        Path wf = a.resolve(".github/workflows/kit-pr-review.yml");
        String y = new String(Files.readAllBytes(wf), StandardCharsets.UTF_8);
        assertTrue(y.contains("anthropics/claude-code-action@v1") && y.contains("secrets.CLAUDE_CODE_OAUTH_TOKEN")
                && y.contains("--max-turns 12") && y.contains("draft == false") && y.contains("pull-requests: write"), y);
        assertFalse(y.contains("__KIT_REPO__"), "팀 키트 주소를 채움");
        assertFalse(Files.exists(a.resolve("AGENTS.md.kit-draft.md")) || !new String(Files.readAllBytes(a.resolve("AGENTS.md")), StandardCharsets.UTF_8).startsWith("# shop"),
                "--team 없이 --ci 만 쓰면 AGENTS.md는 그대로");
        assertTrue(output().contains("CLAUDE_CODE_OAUTH_TOKEN") && output().contains("claude setup-token"), output());
        Files.write(wf, "# 팀이 고친 파일\n".getBytes(StandardCharsets.UTF_8));
        captured.reset();
        assertEquals(0, kit("init", "--ci", "--dir", a.toString()));
        assertTrue(output().contains("이미 있어서 그대로"), output());
        assertEquals("# 팀이 고친 파일\n", new String(Files.readAllBytes(wf), StandardCharsets.UTF_8));
    }

    @Test
    void 내_PR에_새로_달린_자동_리뷰만_한_번_알린다() throws Exception {
        Path fake = tmp.resolve("fakegh");
        Files.createDirectories(fake);
        write(fake.resolve("list.json"), "[{\"number\":12,\"title\":\"주문 취소\",\"url\":\"https://github.com/acme/shop/pull/12\"}]");
        write(fake.resolve("view.json"), "{\"comments\":[{\"author\":{\"login\":\"minsu\"},\"body\":\"LGTM\",\"createdAt\":\"2026-12-23T01:00:00Z\"},"
                + "{\"author\":{\"login\":\"claude\"},\"body\":\"## 리뷰 요약\\n확인된 문제 2건: 트랜잭션 안 외부 호출\",\"createdAt\":\"2026-12-23T02:00:00Z\"}]}");
        Path gh;
        if (kit.core.WindowsShortcut.isWindows()) {
            gh = fake.resolve("gh.cmd");
            write(gh, "@echo off\r\nif \"%2\"==\"list\" (type \"" + fake.resolve("list.json") + "\") else (type \"" + fake.resolve("view.json") + "\")\r\n");
        } else {
            gh = fake.resolve("gh");
            write(gh, "#!/bin/sh\nif [ \"$2\" = list ]; then cat '" + fake.resolve("list.json") + "'; else cat '" + fake.resolve("view.json") + "'; fi\n");
            gh.toFile().setExecutable(true);
        }
        System.setProperty("kit.gh", gh.toString());
        try {
            captured.reset();
            assertEquals(0, kit("pr-notes", "--auto", "--project", a.toString()));
            assertTrue(output().contains("[팀 AI 키트] 내 PR 자동 리뷰: #12 주문 취소 — 리뷰 요약") && output().contains("/pull/12"), output());
            assertFalse(output().contains("LGTM"), "사람 코멘트는 뺌");
            captured.reset();
            assertEquals(0, kit("pr-notes", "--auto", "--project", a.toString()));
            assertEquals("", output().trim(), "이미 알린 건 다시 안 알림");
        } finally {
            System.clearProperty("kit.gh");
        }
    }

    @Test
    void 세션_시작_알림은_가장_중요한_하나만_보여_주고_나머지는_개수만_알린다() throws Exception {
        String yesterday = java.time.LocalDate.now().minusDays(1).toString();
        commitAt(a, "src/order/OrderService.java", "class OrderService { int a; }\n", "feat: 주문 취소", yesterday + "T10:00:00");
        run(b, "checkout", "-qb", "feat/payment");
        write(b.resolve("src/order/OrderService.java"), "class OrderService { int paid; }\n");
        run(b, "commit", "-qam", "결제");
        run(b, "push", "-q", "origin", "feat/payment");
        write(a.resolve("src/order/OrderService.java"), "class OrderService { int status; }\n");

        captured.reset();
        assertEquals(0, kit("hello", "--auto", "--project", a.toString()));
        String[] lines = output().trim().split("\\R");
        assertEquals(2, lines.length, output());
        assertTrue(lines[0].startsWith("[팀 AI 키트] 작업 충돌 주의") && lines[0].contains("(담당: 민수)"), "충돌이 어제 메모 초안보다 먼저: " + output());
        assertTrue(lines[1].contains("그 밖에 알림 1개") && lines[1].contains("키트 알림 보여줘"), output());
        assertFalse(output().contains("마무리 메모 없이"), "나머지는 펼치지 않음");

        captured.reset();
        assertEquals(0, kit("notices"));
        assertTrue(output().contains("작업 충돌 주의") && output().contains("마무리 메모 없이 지나간 날(" + yesterday), "전부는 kit notices 로: " + output());

        Path plain = Files.createDirectories(tmp.resolve("plain"));
        captured.reset();
        assertEquals(0, kit("hello", "--auto", "--project", plain.toString()));
        assertEquals("", output().trim(), "git 저장소가 아니고 설정도 없으면 조용히");
        assertEquals(Arrays.asList("[팀 AI 키트] 지난주(W51) 팀 3명\n이어지는 줄", "[팀 AI 키트] 내 PR 자동 리뷰: #3"),
                kit.command.HelloCommand.notices("[팀 AI 키트] 지난주(W51) 팀 3명\n이어지는 줄\n[팀 AI 키트] 내 PR 자동 리뷰: #3"), "이어지는 줄은 앞 알림에 붙음");
        assertTrue(kit.command.HelloCommand.summary(Arrays.asList("[팀 AI 키트] 지난주(W51) 팀 3명", "[팀 AI 키트] 내 PR 자동 리뷰: #3"))
                .startsWith("[팀 AI 키트] 내 PR 자동 리뷰"));
    }

    void commitAt(Path dir, String file, String text, String msg, String when) throws Exception {
        write(dir.resolve(file), text);
        run(dir, "add", "-A");
        ProcessBuilder pb = new ProcessBuilder("git", "commit", "-qm", msg).directory(dir.toFile()).redirectErrorStream(true);
        pb.environment().put("GIT_AUTHOR_DATE", when);
        pb.environment().put("GIT_COMMITTER_DATE", when);
        Process p = pb.start();
        p.getInputStream().close();
        assertEquals(0, p.waitFor());
    }

    static String run(Path dir, String... args) throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<String>(Arrays.asList("git", "-c", "user.name=t", "-c", "user.email=t@t"));
        if (Files.exists(dir.resolve(".git"))) {
            cmd = new java.util.ArrayList<String>(java.util.Collections.singletonList("git"));   // 복제본은 자기 user 설정을 쓴다
        }
        cmd.addAll(Arrays.asList(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = p.getInputStream().read(buf)) > 0) {
            bo.write(buf, 0, n);
        }
        String out = new String(bo.toByteArray(), StandardCharsets.UTF_8).trim();
        assertEquals(0, p.waitFor(), String.join(" ", cmd) + "\n" + out);
        return out;
    }

    static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }
}
