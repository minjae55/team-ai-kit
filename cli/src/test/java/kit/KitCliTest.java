package kit;

import kit.core.Git;
import kit.core.LockFile;
import kit.core.ManagedBlock;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 가짜 키트 레포와 가짜 홈 폴더로 실제 명령을 실행해 본다. 실제 홈 폴더는 건드리지 않는다. */
class KitCliTest {

    @TempDir Path tmp;
    Path home;
    Path origin;
    ByteArrayOutputStream captured;
    PrintStream realOut;

    @BeforeEach
    void setUp() throws IOException {
        home = Files.createDirectories(tmp.resolve("home"));
        Files.createDirectories(home.resolve(".claude"));
        Files.createDirectories(home.resolve(".codex"));
        origin = Files.createDirectories(tmp.resolve("origin"));
        git(origin, "init", "--quiet", "-b", "main");
        git(origin, "config", "user.email", "test@example.com");
        git(origin, "config", "user.name", "test");
        write(origin.resolve("kit/skills/incident-analysis/SKILL.md"), "---\nname: incident-analysis\ndescription: test\n---\n> 이름: 장애 원인 분석\n");
        write(origin.resolve("kit/context/AGENTS.md"), "# 팀 공통 원칙\n- 운영에는 읽기만 한다\n");
        commitAndTag("v0.1.0");
        // 실제 시작 메뉴 바로가기와 사용자 PATH(레지스트리)는 건드리지 않는다
        kit.core.WindowsShortcutTestHook.path(tmp.resolve("start-menu").resolve(kit.core.WindowsShortcut.NAME));
        kit.command.UninstallCommandTestHook.userPathOff(true);

        realOut = System.out;
        captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, "UTF-8"));
    }

    @AfterEach
    void tearDown() {
        System.setOut(realOut);
        kit.core.WindowsShortcutTestHook.path(null);
        kit.command.UninstallCommandTestHook.userPathOff(false);
    }

    int kit(String... args) {
        String[] all = new String[args.length + 4];
        all[0] = "--home";
        all[1] = home.toString();
        all[2] = "--repo";
        all[3] = origin.toString();
        System.arraycopy(args, 0, all, 4, args.length);
        return Main.run(all);
    }

    /** 링크로 깔렸는지. Windows는 기본이 복사 설치이고, 링크를 못 만드는 PC도 복사로 대신 깔리므로 폴더면 된다 */
    static boolean installed(Path skill) {
        return Files.isSymbolicLink(skill) || ((kit.core.WindowsShortcut.isWindows() || !linksWork()) && Files.isDirectory(skill));
    }

    static Boolean links;
    static boolean linksWork() {
        if (links == null) {
            try {
                Path d = Files.createTempDirectory("kit-link");
                Files.createSymbolicLink(d.resolve("l"), d);
                links = true;
            } catch (IOException | UnsupportedOperationException e) {
                links = false;
            }
        }
        return links;
    }

    String output() {
        return new String(captured.toByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    void root_and_command_groups_show_their_available_commands() {
        assertEquals(0, kit());
        assertTrue(output().contains("install") && output().contains("doctor"), output());

        captured.reset();
        assertEquals(0, kit("--version"));
        assertTrue(output().startsWith("kit "), output());

        for (String[] group : new String[][]{
                {"archive", "add", "list", "send", "scenario"},
                {"auto", "on", "off", "status"},
                {"skill", "enable", "disable"}
        }) {
            captured.reset();
            assertEquals(0, kit(group[0]));
            String plain = output().replaceAll("\u001B\\[[;\\d]*m", "");  // Windows에서는 picocli가 도움말에 색상 코드를 넣는다
            for (int i = 1; i < group.length; i++) {
                assertTrue(plain.matches("(?s).*\\R\\s+" + group[i] + "\\s+[^\\r\\n]+.*"), output());
            }
        }
    }

    @Test
    void init_prints_a_draft_without_creating_files() throws IOException {
        Path project = Files.createDirectory(tmp.resolve("project"));
        write(project.resolve("build.gradle"), "plugins { id 'org.springframework.boot' }\n"
                + "dependencies { implementation 'org.springframework.boot:spring-boot-starter-web' }\n");

        assertEquals(0, kit("init", "--dir", project.toString(), "--print"));

        assertTrue(output().contains("Spring Boot (Gradle)"), output());
        assertFalse(Files.exists(project.resolve("AGENTS.md")));
        assertFalse(Files.exists(project.resolve("CLAUDE.md")));
    }

    @Test
    void 하루_마무리_메모는_저장되고_다음_날_세션을_열면_내일_시작점을_한_번만_알린다() throws Exception {
        Path repo = Files.createDirectories(home.resolve("shop"));
        gitRun(repo, "init", "-q");
        java.io.InputStream in = System.in;
        try {
            System.setIn(new java.io.ByteArrayInputStream(("## 오늘 한 일\n- 결제 승인 분리\n\n## 남은 일\n- 테스트 1개 실패\n\n"
                    + "## 내일 시작점\n1. PaymentService.java:42 — 실패 테스트부터\n2. PR 올리기\n").getBytes(StandardCharsets.UTF_8)));
            assertEquals(0, kit("note", "--save", "--project", repo.toString(), "--today", "2026-12-23"));
        } finally {
            System.setIn(in);
        }
        assertTrue(Files.exists(home.resolve(".kit/notes/shop/2026-12-23.md")), "저장소 밖(~/.kit)에 저장");
        captured.reset();
        assertEquals(0, kit("note", "--morning", "--project", repo.toString(), "--today", "2026-12-23"));
        assertEquals("", output().trim(), "같은 날에는 알리지 않음");
        captured.reset();
        assertEquals(0, kit("note", "--morning", "--project", repo.toString(), "--today", "2026-12-24"));
        assertTrue(output().contains("내일 시작점: PaymentService.java:42 — 실패 테스트부터 / PR 올리기"), output());
        captured.reset();
        assertEquals(0, kit("note", "--morning", "--project", repo.toString(), "--today", "2026-12-24"));
        assertEquals("", output().trim(), "한 번만");
    }

    @Test
    void 작업_충돌_감지는_내가_바꾸는_파일을_팀원_원격_브랜치도_바꾸면_알린다() throws Exception {
        Path remote = home.resolve("remote.git");
        gitRun(home, "init", "-q", "--bare", "-b", "main", remote.toString());
        Path a = home.resolve("a");
        gitRun(home, "clone", "-q", remote.toString(), a.toString());
        write(a.resolve("Order.java"), "class Order {}\n");
        write(a.resolve("Cart.java"), "class Cart {}\n");
        write(a.resolve("Pay.java"), "class Pay {}\n");
        gitRun(a, "add", "-A");
        gitRun(a, "commit", "-qm", "init");
        gitRun(a, "push", "-q", "origin", "HEAD:main");
        gitRun(a, "remote", "set-head", "origin", "main");

        Path b = home.resolve("b");
        gitRun(home, "clone", "-q", remote.toString(), b.toString());
        gitRun(b, "checkout", "-qb", "feat/payment");
        write(b.resolve("Order.java"), "class Order { int paid; }\n");
        write(b.resolve("Pay.java"), "class Pay { int x; }\n");
        gitRun(b, "-c", "user.name=민수", "-c", "user.email=minsu@example.com", "commit", "-qam", "결제");
        gitRun(b, "push", "-q", "origin", "feat/payment");

        gitRun(a, "config", "user.email", "me@example.com");
        captured.reset();
        assertEquals(0, kit("conflicts", "--project", a.toString()));
        assertTrue(output().contains("아직 바꾼 파일이 없어요"), output());
        write(a.resolve("Order.java"), "class Order { int status; }\n");
        write(a.resolve("Cart.java"), "class Cart { int n; }\n");
        captured.reset();
        assertEquals(0, kit("conflicts", "--project", a.toString()));
        assertTrue(output().contains("`Order.java` 민수(feat/payment,") && output().contains("전)도 수정 중"), output());
        assertFalse(output().contains("Cart.java") || output().contains("Pay.java"), "겹치는 파일만");

        gitRun(a, "checkout", "-qb", "feat/order");
        gitRun(a, "commit", "-qam", "주문");
        String head = gitRun(a, "rev-parse", "HEAD");
        java.io.InputStream in = System.in;
        try {
            System.setIn(new java.io.ByteArrayInputStream(("refs/heads/feat/order " + head + " refs/heads/feat/order " + "0000000000000000000000000000000000000000\n").getBytes(StandardCharsets.UTF_8)));
            captured.reset();
            assertEquals(0, kit("review", "--from-hook", "--dry-run", "--project", a.toString()));
        } finally {
            System.setIn(in);
        }
        assertTrue(output().contains("작업 충돌 주의(푸시): `Order.java` 민수(feat/payment,"), "푸시하는 순간 터미널에 알림: " + output());
        assertTrue(new String(Files.readAllBytes(home.resolve(".kit/reviews/pending")), StandardCharsets.UTF_8).contains("작업 충돌 주의(푸시)"), "다음 AI 대화에도 한 번");

        captured.reset();
        assertEquals(0, kit("conflicts", "--auto", "--no-fetch", "--project", b.toString()));
        assertEquals("", output().trim(), "내 커밋만 있는 브랜치는 알리지 않음 (민수 쪽에서는 겹치는 팀원 브랜치 없음)");
    }

    @Test
    void 팀_시작_초안은_자동_리뷰와_기능_폴더별_담당_표와_팀_규칙을_넣는다() throws IOException {
        Path p = Files.createDirectories(tmp.resolve("teamproj"));
        git(p, "init", "--quiet", "-b", "main");   // 임시 폴더가 다른 git 저장소(예: 홈 폴더) 안에 있어도 그 저장소의 AGENTS.md를 고치지 않게
        for (String m : new String[]{"order", "product", "user"}) {
            Files.createDirectories(p.resolve("src/main/java/com/acme/shop/domain/" + m));
        }
        Files.createDirectories(p.resolve("src/main/java/com/acme/shop/global"));
        write(p.resolve("gradlew"), "#!/bin/sh\n");
        write(p.resolve("frontend/package.json"), "{\"scripts\":{\"dev\":\"vite\"}}\n");
        assertEquals(0, kit("init", "--team", "--dir", p.toString()));
        String a = new String(Files.readAllBytes(p.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertTrue(a.matches("(?s).*KIT_REVIEW\\s*=\\s*push.*"), "팀원 모두 자동 리뷰");
        assertTrue(a.contains("기능 폴더: `src/main/java/com/acme/shop/domain/`"), a);
        assertTrue(a.contains("| `order/` | (확인 필요) | (이름) |") && a.contains("| `frontend/` |"), a);
        assertFalse(a.contains("`global/`"), "domain 아래 기능만");
        assertTrue(a.contains("./gradlew test") && a.contains("npm run dev"), a);
        assertTrue(a.contains("## 팀 규칙") && a.contains("@Transactional 안에서") && !a.contains("## 규칙\n"), a);

        assertEquals(0, kit("rule", "--add", "Controller에 @Valid를 붙인다", "--why", "검증 누락", "--project", p.toString()));
        a = new String(Files.readAllBytes(p.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertTrue(a.indexOf("@Valid") > a.indexOf("## 팀 규칙") && a.indexOf("@Valid") < a.indexOf("## 커밋과 PR"), "교정 규칙은 팀 규칙 절에 들어감");
    }

    @Test
    void init_creates_guides_and_keeps_existing_guides_on_a_second_run() throws IOException {
        Path project = Files.createDirectory(tmp.resolve("project"));
        Path agents = project.resolve("AGENTS.md");
        Path claude = project.resolve("CLAUDE.md");

        assertEquals(0, kit("init", "--dir", project.toString()));
        assertTrue(Files.size(agents) > 0);
        assertEquals("@AGENTS.md\n", new String(Files.readAllBytes(claude), StandardCharsets.UTF_8));

        write(agents, "# 직접 쓴 프로젝트 지침\n");
        write(claude, "# 직접 쓴 Claude Code 지침\n");
        assertEquals(0, kit("init", "--dir", project.toString()));

        assertEquals("# 직접 쓴 프로젝트 지침\n", new String(Files.readAllBytes(agents), StandardCharsets.UTF_8));
        assertEquals("# 직접 쓴 Claude Code 지침\n", new String(Files.readAllBytes(claude), StandardCharsets.UTF_8));
        assertTrue(Files.size(project.resolve("AGENTS.kit-draft.md")) > 0);
    }

    @Test
    void install_links_skills_and_connects_context_for_both_tools() throws IOException {
        assertEquals(0, kit("install"));

        Path claudeSkill = home.resolve(".claude/skills/incident-analysis");
        Path codexSkill = home.resolve(".agents/skills/incident-analysis");
        assertTrue(installed(claudeSkill));
        assertTrue(installed(codexSkill));
        assertTrue(Files.exists(claudeSkill.resolve("SKILL.md")));

        String claudeMd = ManagedBlock.read(home.resolve(".claude/CLAUDE.md"));
        assertTrue(claudeMd.contains(ManagedBlock.START));
        assertTrue(claudeMd.contains("@" + home.resolve(".kit/repo/kit/context/AGENTS.md")));

        String codexMd = ManagedBlock.read(home.resolve(".codex/AGENTS.md"));
        assertTrue(codexMd.contains("운영에는 읽기만 한다"), "Codex에는 내용을 복사");

        LockFile lock = LockFile.readOrNull(home.resolve(".kit/kit.lock.json"));
        assertEquals("v0.1.0", lock.version);
        assertEquals(Arrays.asList("incident-analysis"), lock.tool("claude").skills);
        assertTrue(lock.tool("claude").contextFileCreated);
    }

    @Test
    void 기록에서_빠졌어도_키트_저장소를_가리키는_링크는_키트_것으로_되찾는다() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(linksWork() && !kit.core.WindowsShortcut.isWindows());
        assertEquals(0, kit("install"));
        Path lockFile = home.resolve(".kit/kit.lock.json");
        String lock = new String(Files.readAllBytes(lockFile), StandardCharsets.UTF_8);
        Files.write(lockFile, lock.replace("\"incident-analysis\"", "").replace("[ ,", "[").replace(", ]", "]")
                .getBytes(StandardCharsets.UTF_8));   // 동시에 돈 sync 가 기록을 덮어쓴 상황
        assertFalse(new String(Files.readAllBytes(lockFile), StandardCharsets.UTF_8).contains("incident-analysis"), "준비: 기록에서 뺌");
        captured.reset();
        assertEquals(0, kit("sync"));
        assertFalse(output().contains("개인 스킬 보호"), output());
        assertTrue(new String(Files.readAllBytes(lockFile), StandardCharsets.UTF_8).contains("incident-analysis"), "기록 복구");
        assertEquals(0, kit("skill", "disable", "incident-analysis"));
        assertFalse(Files.exists(home.resolve(".claude/skills/incident-analysis"), java.nio.file.LinkOption.NOFOLLOW_LINKS), "이제 끌 수 있음");
    }

    @Test
    void 맥에서는_화면을_여는_앱을_만들고_제거할_때_지운다() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(kit.core.MacApp.isMac(), "macOS에서만");
        assertEquals(0, kit("install"));
        kit.core.KitEnv env = new kit.core.KitEnv(home, "unused");
        assertFalse(kit.core.MacApp.ensure(env), "kit 실행 파일이 없으면 만들지 않음");
        write(home.resolve(".kit/bin/kit"), "#!/bin/bash\n");

        assertTrue(kit.core.MacApp.ensure(env), kit.core.MacApp.lastError);
        Path app = home.resolve("Applications/팀 AI 키트.app");
        Path exec = app.resolve("Contents/MacOS/kit-ui");
        assertTrue(Files.isExecutable(exec));
        String script = new String(Files.readAllBytes(exec), StandardCharsets.UTF_8);
        assertTrue(script.contains(home.resolve(".kit/bin/kit") + "' ui --background"), script);
        assertTrue(new String(Files.readAllBytes(app.resolve("Contents/Info.plist")), StandardCharsets.UTF_8)
                .contains("<string>kit-ui</string>"));
        assertTrue(Files.size(app.resolve("Contents/Resources/AppIcon.icns")) > 1000, "큐브 아이콘을 넣음");
        assertTrue(new String(Files.readAllBytes(app.resolve("Contents/Info.plist")), StandardCharsets.UTF_8)
                .contains("<key>CFBundleIconFile</key><string>AppIcon</string>"));
        assertFalse(kit.core.MacApp.ensure(env), "이미 있으면 다시 만들지 않음");

        captured.reset();
        assertEquals(0, kit("uninstall"));
        assertFalse(Files.exists(app), "제거할 때 앱도 지움: " + output());
    }

    @Test
    void personal_skill_with_same_name_is_never_touched() throws IOException {
        Path personal = home.resolve(".claude/skills/incident-analysis/SKILL.md");
        write(personal, "내 개인 스킬");

        assertEquals(0, kit("install"));

        assertFalse(Files.isSymbolicLink(personal.getParent()));
        assertEquals("내 개인 스킬", ManagedBlock.read(personal));
        assertTrue(output().contains("개인 스킬 보호"));
        LockFile lock = LockFile.readOrNull(home.resolve(".kit/kit.lock.json"));
        assertTrue(lock.tool("claude").skills.isEmpty(), "키트가 만들지 않은 것은 기록하지 않음");

        assertEquals(0, kit("uninstall"));
        assertEquals("내 개인 스킬", ManagedBlock.read(personal), "제거할 때도 그대로");
    }

    @Test
    void user_written_instructions_are_kept_and_backed_up() throws IOException {
        Path claudeMd = home.resolve(".claude/CLAUDE.md");
        write(claudeMd, "# 내가 쓴 지침\n- 답은 짧게\n");

        assertEquals(0, kit("install"));
        assertEquals(0, kit("install"));

        String text = ManagedBlock.read(claudeMd);
        assertTrue(text.startsWith("# 내가 쓴 지침\n- 답은 짧게\n"));
        assertEquals(text.indexOf(ManagedBlock.START_PREFIX), text.lastIndexOf(ManagedBlock.START_PREFIX), "두 번 설치해도 구역은 하나");
        assertEquals("# 내가 쓴 지침\n- 답은 짧게\n", ManagedBlock.read(claudeMd.resolveSibling("CLAUDE.md.kit-backup")));

        assertEquals(0, kit("uninstall"));
        assertEquals("# 내가 쓴 지침\n- 답은 짧게\n", ManagedBlock.read(claudeMd).replaceAll("\\n+$", "\n"));
        assertFalse(Files.exists(home.resolve(".codex/AGENTS.md")), "키트가 새로 만든 파일은 비면 지움");
        assertFalse(Files.exists(home.resolve(".claude/skills/incident-analysis")));
    }

    @Test
    void 팀_저장소를_두_번째_출처로_연결하면_팀_스킬과_팀_원칙이_더해지고_끊으면_빠진다() throws IOException {
        assertEquals(0, kit("install"));
        Path teamRepo = Files.createDirectories(tmp.resolve("team"));
        git(teamRepo, "init", "--quiet", "-b", "main");
        git(teamRepo, "config", "user.email", "test@example.com");
        git(teamRepo, "config", "user.name", "test");
        write(teamRepo.resolve("skills/order-rules/SKILL.md"), "---\nname: order-rules\ndescription: team\n---\n");
        write(teamRepo.resolve("skills/incident-analysis/SKILL.md"), "---\nname: incident-analysis\ndescription: 팀이 고친 버전\n---\n");
        write(teamRepo.resolve("context/AGENTS.md"), "# 우리 팀 원칙\n- 주문 금액은 BigDecimal\n");
        git(teamRepo, "add", "-A");
        git(teamRepo, "commit", "--quiet", "-m", "팀 스킬");

        assertEquals(0, kit("team", "source", teamRepo.toString()));
        assertTrue(installed(home.resolve(".claude/skills/order-rules")), "팀 스킬 설치");
        assertTrue(ManagedBlock.read(home.resolve(".claude/skills/incident-analysis/SKILL.md")).contains("팀이 고친 버전"), "같은 이름이면 팀 스킬이 대신");
        assertTrue(ManagedBlock.read(home.resolve(".claude/CLAUDE.md")).contains("@" + home.resolve(".kit/team-repo/context/AGENTS.md")), "Claude는 팀 원칙도 불러옴");
        String codex = ManagedBlock.read(home.resolve(".codex/AGENTS.md"));
        assertTrue(codex.contains("운영에는 읽기만 한다") && codex.contains("주문 금액은 BigDecimal"), "Codex에는 공용 + 팀 원칙 복사");
        assertTrue(output().contains("팀 저장소 연결"));

        // 팀 저장소만 바뀌어도(키트 버전 그대로) sync 가 가져온다
        write(teamRepo.resolve("skills/order-rules/SKILL.md"), "---\nname: order-rules\ndescription: team v2\n---\n");
        write(teamRepo.resolve("skills/pay-rules/SKILL.md"), "---\nname: pay-rules\ndescription: team\n---\n");
        git(teamRepo, "add", "-A");
        git(teamRepo, "commit", "--quiet", "-m", "팀 스킬 추가");
        captured.reset();
        assertEquals(0, kit("sync"));
        String out = output();
        assertTrue(out.contains("새 팀 스킬: pay-rules"), out);
        assertTrue(out.contains("바뀐 팀 스킬: order-rules"), out);
        assertTrue(installed(home.resolve(".claude/skills/pay-rules")));
        assertEquals("v0.1.0", LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).version, "공용 키트 버전은 그대로");

        assertEquals(0, kit("team", "source", "--off"));
        assertFalse(Files.exists(home.resolve(".claude/skills/order-rules"), java.nio.file.LinkOption.NOFOLLOW_LINKS), "끊으면 팀 스킬 제거");
        assertTrue(ManagedBlock.read(home.resolve(".claude/skills/incident-analysis/SKILL.md")).contains("description: test"), "공용 스킬로 돌아옴");
        assertFalse(ManagedBlock.read(home.resolve(".claude/CLAUDE.md")).contains("team-repo"));
        assertFalse(Files.exists(home.resolve(".kit/team-repo")));
    }

    @Test
    void 여러_팀에_속하면_팀마다_스킬과_원칙이_함께_설치되고_한_팀만_끊을_수_있다() throws IOException {
        assertEquals(0, kit("install"));
        Path a = teamRepo("stylehub", "stylehub-rules", "- 스타일허브는 BigDecimal");
        Path b = teamRepo("fitlog", "fitlog-rules", "- 핏로그는 Kotlin");

        assertEquals(0, kit("team", "source", a.toString(), "--add"));   // 팀이 없으면 첫 팀이 된다
        assertEquals(0, kit("team", "source", b.toString(), "--add"));
        LockFile lock = LockFile.readOrNull(home.resolve(".kit/kit.lock.json"));
        assertEquals(a.toString(), lock.teamRepo);
        assertEquals(java.util.Collections.singletonList(b.toString()), lock.extraTeams);
        assertTrue(installed(home.resolve(".claude/skills/stylehub-rules")) && installed(home.resolve(".claude/skills/fitlog-rules")), "두 팀 스킬 모두");
        String claude = ManagedBlock.read(home.resolve(".claude/CLAUDE.md")).replace('\\', '/');
        assertTrue(claude.contains("team-repo/context/AGENTS.md") && claude.contains("teams/"), "Claude는 두 팀 원칙을 모두 불러옴: " + claude);
        String codex = ManagedBlock.read(home.resolve(".codex/AGENTS.md"));
        assertTrue(codex.contains("스타일허브는 BigDecimal") && codex.contains("핏로그는 Kotlin"), "Codex에는 두 팀 원칙 모두 복사");
        assertEquals(0, kit("team", "source", b.toString(), "--add"), "이미 연결한 팀은 그대로");

        assertEquals(0, kit("team", "source", b.toString(), "--off"));
        assertFalse(Files.exists(home.resolve(".claude/skills/fitlog-rules"), java.nio.file.LinkOption.NOFOLLOW_LINKS), "끊은 팀 스킬만 빠짐");
        assertTrue(installed(home.resolve(".claude/skills/stylehub-rules")), "다른 팀은 그대로");
        assertFalse(ManagedBlock.read(home.resolve(".codex/AGENTS.md")).contains("핏로그는 Kotlin"));
        assertTrue(LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).extraTeams.isEmpty());
    }

    private Path teamRepo(String name, String skill, String rule) throws IOException {
        Path r = Files.createDirectories(tmp.resolve(name));
        git(r, "init", "--quiet", "-b", "main");
        git(r, "config", "user.email", "test@example.com");
        git(r, "config", "user.name", "test");
        write(r.resolve("skills/" + skill + "/SKILL.md"), "---\nname: " + skill + "\ndescription: team\n---\n");
        write(r.resolve("context/AGENTS.md"), "# " + name + " 팀 원칙\n" + rule + "\n");
        write(r.resolve("team.json"), "{\"name\":\"" + name + "\",\"members\":[]}\n");
        git(r, "add", "-A");
        git(r, "commit", "--quiet", "-m", "팀");
        return r;
    }

    @Test
    void sync_picks_up_new_tag_and_new_skill() throws IOException {
        assertEquals(0, kit("install"));

        write(origin.resolve("kit/skills/query-analysis/SKILL.md"), "---\nname: query-analysis\ndescription: test\n---\n");
        write(origin.resolve("kit/skills/incident-analysis/SKILL.md"), "---\nname: incident-analysis\ndescription: test v2\n---\n");
        write(origin.resolve("kit/context/AGENTS.md"), "# 팀 공통 원칙\n- 근거를 붙인다\n");
        write(origin.resolve("CHANGELOG.md"), "# 변경 기록\n\n## v0.2.0 (2026-11-27)\n- 새 스킬: query-analysis\n\n## v0.1.0\n- 첫 버전\n");
        commitAndTag("v0.2.0");

        assertEquals(0, kit("sync"));

        assertTrue(installed(home.resolve(".claude/skills/query-analysis")));
        assertTrue(ManagedBlock.read(home.resolve(".codex/AGENTS.md")).contains("근거를 붙인다"), "Codex 복사본도 갱신");
        assertEquals("v0.2.0", LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).version);
        String out = output();
        assertTrue(out.contains("바뀐 내용 (v0.1.0 → v0.2.0)"));
        assertTrue(out.contains("새 스킬: query-analysis"));
        assertTrue(out.contains("바뀐 스킬: incident-analysis"));
        assertTrue(out.contains("팀 공통 지식(kit/context)이 바뀌었습니다"));
        assertTrue(out.contains("- v0.2.0"), "변경 내역에 커밋 제목");
        assertTrue(out.contains("- 새 스킬: query-analysis"), "CHANGELOG 절");
        assertFalse(out.contains("첫 버전"), "다른 버전의 CHANGELOG는 안 보여 줌");
        assertFalse(out.contains("kit 명령"), "cli를 안 바꿨으면 kit 명령 안내 없음");
    }

    @Test
    void 이전_버전_변경이_빠진_태그는_건너뛰고_그_뒤_정상_태그는_받는다() throws IOException {
        assertEquals(0, kit("install"));
        write(origin.resolve("kit/skills/query-analysis/SKILL.md"), "---\nname: query-analysis\ndescription: test\n---\n");
        commitAndTag("v0.2.0");
        // 다른 세션이 v0.2.0 을 받지 않은 폴더에서 배포한 경우
        git(origin, "checkout", "--quiet", "-b", "stale", "v0.1.0");
        write(origin.resolve("kit/context/AGENTS.md"), "# 팀 공통 원칙\n- 오래된 폴더에서 고침\n");
        commitAndTag("v0.3.0");
        git(origin, "checkout", "--quiet", "main");

        assertEquals(0, kit("sync"));
        assertEquals("v0.2.0", LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).version);
        assertTrue(installed(home.resolve(".claude/skills/query-analysis")), "v0.2.0 기능이 사라지지 않음");
        assertTrue(output().contains("건너뜁니다: v0.3.0"), output());

        git(origin, "merge", "--quiet", "--no-edit", "stale");
        git(origin, "tag", "v0.4.0");
        assertEquals(0, kit("sync"));
        assertEquals("v0.4.0", LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).version);
        assertTrue(installed(home.resolve(".claude/skills/query-analysis")));
    }

    @Test
    void 롤백_태그를_건너뛴_뒤_main에서_만든_태그는_롤백_태그를_품지_않아도_받는다() throws IOException {
        git(origin, "checkout", "--quiet", "-b", "stale", "v0.1.0");
        git(origin, "checkout", "--quiet", "main");
        write(origin.resolve("a.txt"), "2");
        commitAndTag("v0.2.0");
        git(origin, "checkout", "--quiet", "stale");
        write(origin.resolve("b.txt"), "3");
        commitAndTag("v0.3.0");
        git(origin, "checkout", "--quiet", "main");
        write(origin.resolve("a.txt"), "4");
        commitAndTag("v0.4.0");
        assertEquals("v0.4.0", Git.latestTag(origin));
        java.util.List<String> skipped = new java.util.ArrayList<>();
        git(origin, "tag", "-d", "v0.4.0");
        assertEquals("v0.2.0", Git.latestTag(origin, skipped));
        assertEquals(java.util.Collections.singletonList("v0.3.0"), skipped);
    }

    @Test
    void 여러_버전을_건너뛰어도_중간_버전_CHANGELOG까지_보여_준다() throws IOException {
        assertEquals(0, kit("install"));
        write(origin.resolve("CHANGELOG.md"), "# 변경 기록\n\n## v0.2.0 (2026-11-27)\n- 둘째 소식\n");
        commitAndTag("v0.2.0");
        write(origin.resolve("CHANGELOG.md"), "# 변경 기록\n\n## v0.3.0 (2026-11-28)\n- 셋째 소식\n\n## v0.2.0 (2026-11-27)\n- 둘째 소식\n\n## v0.1.0\n- 첫 버전\n");
        commitAndTag("v0.3.0");

        assertEquals(0, kit("sync"));
        String out = output();
        assertTrue(out.contains("바뀐 내용 (v0.1.0 → v0.3.0)"), out);
        assertTrue(out.contains("[v0.3.0 (2026-11-28)]") && out.contains("- 셋째 소식"), out);
        assertTrue(out.contains("[v0.2.0 (2026-11-27)]") && out.contains("- 둘째 소식"), "건너뛴 버전 소식도");
        assertTrue(out.indexOf("셋째 소식") < out.indexOf("둘째 소식"), "최신부터");
        assertFalse(out.contains("첫 버전"), "이미 받은 버전은 빼기");
    }

    @Test
    void AI_도구_설치는_정해진_도구만_받는다() {
        kit.core.KitEnv env = new kit.core.KitEnv(tmp.resolve("inst-home"), "unused");
        java.util.Map<String, Object> r = new kit.ui.AgentLauncher(env).install("claude; rm -rf ~");
        assertEquals(1, r.get("code"));
        assertTrue(String.valueOf(r.get("output")).contains("모르는 도구"));
    }

    static void fakeJar(Path jar, String version) throws IOException {
        Files.createDirectories(jar.getParent());
        java.util.jar.Manifest m = new java.util.jar.Manifest();
        m.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
        m.getMainAttributes().put(java.util.jar.Attributes.Name.IMPLEMENTATION_VERSION, version);
        try (java.util.jar.JarOutputStream o = new java.util.jar.JarOutputStream(Files.newOutputStream(jar), m)) {
            o.flush();
        }
    }

    @Test
    void kit_실행_파일이_옛_버전에_머물면_알아챈다() throws IOException {
        kit.core.KitEnv env = new kit.core.KitEnv(tmp.resolve("old-home"), "unused");
        Path bin = env.kitDir().resolve("bin");
        fakeJar(env.repoDir().resolve("dist/kit.jar"), "0.21.0");
        fakeJar(bin.resolve("kit.jar"), "0.18.0");
        assertEquals("0.18.0", kit.core.SelfUpdate.jarVersion(bin.resolve("kit.jar")));
        assertTrue(kit.core.SelfUpdate.outdated(env), "설치 기록과 상관없이 실행 파일 버전으로 판단");
        fakeJar(bin.resolve("kit.jar.new"), "0.21.0");
        assertFalse(kit.core.SelfUpdate.outdated(env), "교체 대기 중이면 오래된 것으로 보지 않음");
        Files.delete(bin.resolve("kit.jar.new"));
        fakeJar(bin.resolve("kit.jar"), "0.21.0");
        assertFalse(kit.core.SelfUpdate.outdated(env));
    }

    @Test
    void 복사_방식에서_바뀐_게_없으면_다시_복사하지_않는다() throws IOException {
        assertEquals(0, kit("install", "--copy"));
        captured.reset();
        assertEquals(0, kit("sync"));
        assertFalse(output().contains("스킬 복사"), output());
        write(origin.resolve("kit/skills/incident-analysis/SKILL.md"), "---\nname: incident-analysis\ndescription: test v2\n---\n");
        commitAndTag("v0.1.1");
        captured.reset();
        assertEquals(0, kit("sync"));
        assertTrue(output().contains("스킬 복사 incident-analysis"), "바뀐 스킬만 다시 복사");
        assertTrue(new String(Files.readAllBytes(home.resolve(".claude/skills/incident-analysis/SKILL.md")), StandardCharsets.UTF_8).contains("test v2"));
    }

    @Test
    void sync_tells_when_kit_command_itself_changed() throws IOException {
        assertEquals(0, kit("install"));
        write(origin.resolve("install.sh"), "#!/usr/bin/env bash\necho new\n");
        commitAndTag("v0.1.1");

        assertEquals(0, kit("sync"));
        // install.sh로 설치하지 않은 환경(~/.kit/bin/kit.jar 없음)에서는 자동 교체 대신 안내만 한다
        assertTrue(output().contains("kit 명령 자체가 바뀌었습니다. 적용하려면: ~/.kit/repo/install.sh"));
    }

    @Test
    void sync_says_up_to_date_when_nothing_changed() {
        assertEquals(0, kit("install"));
        assertEquals(0, kit("sync"));
        assertTrue(output().contains("이미 최신입니다: v0.1.0"));
    }

    @Test
    void dry_run_changes_nothing() {
        assertEquals(0, kit("install", "--dry-run"));
        assertFalse(Files.exists(home.resolve(".kit")));
        assertFalse(Files.exists(home.resolve(".claude/skills")));
        assertFalse(Files.exists(home.resolve(".claude/CLAUDE.md")));
    }

    @Test
    void doctor_reports_broken_link() throws IOException {
        assertEquals(0, kit("install"));
        assertEquals(0, kit("doctor"));

        kit.core.Installer.deleteTree(home.resolve(".claude/skills/incident-analysis"));   // Windows는 복사본(폴더)
        assertEquals(1, kit("doctor"));
        assertTrue(output().contains("스킬 incident-analysis 이(가) 없습니다"));
    }

    @Test
    void usage_summary_counts_recent_uses_and_flags_unused_only_after_30_days() throws IOException {
        java.time.Instant now = java.time.Instant.now();
        String old = now.minus(java.time.Duration.ofDays(45)).toString();
        String recent = now.minus(java.time.Duration.ofDays(2)).toString();
        write(home.resolve(".kit/usage.jsonl"),
                "{\"time\":\"" + old + "\",\"skill\":\"perf-report\"}\n"
                + "{\"time\":\"" + recent + "\",\"skill\":\"incident-analysis\"}\n"
                + "{\"time\":\"" + recent + "\",\"skill\":\"incident-analysis\"}\n"
                + "{\"time\":\"" + recent + "\",\"skill\":\"query-analysis\"}\n"
                + "깨진 줄\n");
        kit.core.Usage.Summary sum = new kit.core.Usage(new kit.core.KitEnv(home, "x")).summary(30);
        assertEquals(3, sum.total, "30일 안의 사용만 셈");
        assertEquals(2, sum.bySkill.get("incident-analysis").count);
        assertEquals(0, sum.bySkill.get("perf-report").count, "45일 전 사용은 횟수에서 빠짐");
        assertEquals(old, sum.bySkill.get("perf-report").lastUsed.toString(), "마지막 사용일은 기간과 무관");
        assertTrue(sum.coversDays(30), "기록이 30일 넘음");

        assertEquals(0, kit("install"));
        assertEquals(0, kit("list"));
        String out = output();
        assertTrue(out.contains("스킬 사용 (최근 30일 3회)"), out);
        assertTrue(out.matches("(?s).*incident-analysis\\s+2회\\s+67%.*"), out);

        Path ev = home.resolve(".kit/repo/evals/incident-analysis");
        write(ev.resolve("scenarios/c1/case.json"), "{}");
        write(ev.resolve("scenarios/c2/case.json"), "{}");
        write(ev.resolve("verified.json"), "{\"cases\":{\"c1\":{\"passed\":true,\"date\":\"2026-11-28\"},\"c2\":{\"passed\":false,\"date\":\"2026-11-27\"},\"gone\":{\"passed\":true,\"date\":\"2026-11-29\"}}}");
        captured.reset();
        assertEquals(0, kit("list"));
        assertTrue(output().contains("검증 1/2 · 11-28"), "지워진 시나리오는 세지 않음: " + output());
    }

    @Test
    void rate는_가장_최근_사용_세션에_평가를_남기고_recap이_한_줄로_요약한다() throws IOException {
        assertEquals(0, kit("install"));
        java.time.Instant now = java.time.Instant.now();
        String old = now.minus(java.time.Duration.ofDays(20)).toString();
        String recent = now.minus(java.time.Duration.ofDays(1)).toString();
        write(home.resolve(".kit/usage.jsonl"),
                "{\"time\":\"" + old + "\",\"skill\":\"incident-analysis\",\"session\":\"s0\"}\n"
                + "{\"time\":\"" + recent + "\",\"skill\":\"incident-analysis\",\"session\":\"s1\"}\n"
                + "{\"time\":\"" + recent + "\",\"skill\":\"incident-analysis\",\"session\":\"s2\"}\n");

        assertEquals(2, kit("rate", "incident-analysis", "최고"), "정해진 평가만 받음");
        assertEquals(0, kit("rate", "/incident-analysis", "좋음", "--note", "원인 바로 찾음"));
        assertTrue(output().contains("평가를 남겼습니다: incident-analysis 좋음"), output());
        com.fasterxml.jackson.databind.JsonNode r = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(home.resolve(".kit/ratings.json").toFile());
        assertEquals("up", r.path("s2").path("rating").asText(), "가장 최근 사용 세션에 남김: " + r);
        assertEquals("원인 바로 찾음", r.path("s2").path("note").asText());

        captured.reset();
        assertEquals(0, kit("recap"));
        String line = output().trim();
        assertTrue(line.startsWith("[팀 AI 키트] 지난 7일: 팀 스킬 2번 (장애 원인 분석 2)"), "한국어 이름으로: " + line);
        assertTrue(line.contains("남긴 평가 좋음 1") && !line.contains("별로"), "먼저 남긴 평가만: " + line);
        assertFalse(line.contains("안 쓴 스킬"), "다 썼으면 말하지 않음: " + line);

        // 훅(sync --quiet, recap --hook)은 몇 시간에 한 번만 요약을 낸다
        captured.reset();
        assertEquals(0, kit("sync", "--quiet"));
        assertTrue(output().contains("[팀 AI 키트] 지난 7일"), output());
        captured.reset();
        assertEquals(0, kit("recap", "--hook"));
        assertFalse(output().contains("지난 7일"), "방금 보여 줬으면 조용히: " + output());
        Path mark = home.resolve(".kit/recap-shown");
        Files.setLastModifiedTime(mark, java.nio.file.attribute.FileTime.from(
                now.minus(java.time.Duration.ofHours(kit.command.RecapCommand.EVERY_HOURS + 1))));
        captured.reset();
        assertEquals(0, kit("recap", "--hook"));
        assertTrue(output().contains("지난 7일"), "간격이 지나면 다시: " + output());
    }

    @Test
    void recap_effect는_놓친_스킬과_교정_비율을_추정한다() throws IOException {
        assertEquals(0, kit("install"));
        Path dir = home.resolve(".claude/projects/-work-shop");
        String t = java.time.Instant.now().minus(java.time.Duration.ofHours(2)).toString();
        String[][] sessions = {
                // 첫 요청, 스킬, 이어진 요청
                {"주문 API 응답이 느려졌어", "incident-analysis", "고마워"},
                {"어제 밤 장애 원인 찾아줘", "incident-analysis", "재발 방지책도"},
                {"타임아웃 알림이 왔어", "incident-analysis", "좋아"},
                {"결제 에러가 늘었어", "", "아니 그게 아니라 외부 PG 쪽을 봐줘"},
                {"README 문장 다듬어줘", "", "다시 해 더 짧게"},
                {"회원 가입 화면 문구 정리해줘", "", "좋아 이대로"},
        };
        for (int i = 0; i < sessions.length; i++) {
            StringBuilder b = new StringBuilder();
            b.append(user(t, sessions[i][0]));
            if (!sessions[i][1].isEmpty()) {
                b.append("{\"type\":\"assistant\",\"timestamp\":\"").append(t).append("\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"x\",\"name\":\"Skill\",\"input\":{\"skill\":\"")
                        .append(sessions[i][1]).append("\"}}]}}\n");
            }
            b.append(user(t, sessions[i][2]));
            write(dir.resolve("s" + i + "-0000.jsonl"), b.toString());
        }

        captured.reset();
        assertEquals(0, kit("recap", "--effect"));
        String line = output();
        assertTrue(line.contains("대화 6개"), line);
        assertTrue(line.contains("스킬이 맞는 대화 4개 중 3개에서 사용 (놓침 1: 장애 원인 분석 1)"), line);
        assertTrue(line.contains("교정 비율 스킬 씀 0% vs 안 씀 33%"), "안 쓴 대화 요청 6개 중 교정 2개: " + line);
        assertTrue(line.contains("스킬 쓴 대화 3개 중 바로잡은 대화 0개"), line);

        // 훅은 일주일에 한 번만
        assertTrue(kit.command.RecapCommand.effectHint(new kit.core.KitEnv(home, "unused")) != null);
        assertEquals(null, kit.command.RecapCommand.effectHint(new kit.core.KitEnv(home, "unused")), "방금 보여 줬으면 조용히");
    }

    @Test
    void 스킬을_쓴_직후의_교정만_그_스킬_탓으로_센다() throws IOException {
        assertEquals(0, kit("install"));
        Path dir = home.resolve(".claude/projects/-work-shop");
        String t = java.time.Instant.now().minus(java.time.Duration.ofHours(2)).toString();
        String skill = "{\"type\":\"assistant\",\"timestamp\":\"" + t + "\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"x\",\"name\":\"Skill\",\"input\":{\"skill\":\"incident-analysis\"}}]}}\n";
        // 1) 스킬 결과 바로 뒤에 "아니" → 그 스킬 교정
        write(dir.resolve("a-0000.jsonl"), user(t, "주문 API가 느려졌어") + skill + user(t, "아니 그게 아니라 캐시를 봐줘"));
        // 2) 스킬 뒤 한참 다른 일을 하다가 "아니" → 스킬 탓 아님
        write(dir.resolve("b-0000.jsonl"), user(t, "타임아웃 알림이 왔어") + skill + user(t, "고마워") + user(t, "이제 화면 색 바꿔줘")
                + user(t, "버튼도 키워줘") + user(t, "로고도 바꿔줘") + user(t, "아니 그 색 말고 파란색"));
        // 3) "아니"로 시작하지 않는 반발도 교정으로
        write(dir.resolve("d-0000.jsonl"), user(t, "커밋해줘") + skill + user(t, "지금 뭐하고 있는거야? 브랜치 정리하는데 테스트가 필요해?"));
        for (int i = 0; i < 4; i++) {   // 판단에 필요한 최소 대화 수를 채운다
            write(dir.resolve("c" + i + "-0000.jsonl"), user(t, "README 문장 " + i + " 다듬어줘") + user(t, "좋아"));
        }
        captured.reset();
        assertEquals(0, kit("recap", "--effect"));
        assertTrue(output().contains("스킬 쓴 대화 3개 중 바로잡은 대화 2개"), output());
    }

    private static String user(String time, String text) {
        return "{\"type\":\"user\",\"timestamp\":\"" + time + "\",\"cwd\":\"/work/shop\",\"message\":{\"content\":\"" + text + "\"}}\n";
    }

    @Test
    void 별로_틀림은_고칠_것으로_쌓이고_요약에_뜨고_고치면_사라진다() throws IOException {
        assertEquals(0, kit("install"));
        assertEquals(0, kit("rate", "incident-analysis", "틀림", "--note", "캐시가 아니라 락이 원인", "--session", "a"));
        assertEquals(0, kit("rate", "incident-analysis", "별로", "--session", "b"));
        assertEquals(0, kit("rate", "incident-analysis", "좋음", "--session", "c"));

        captured.reset();
        assertEquals(0, kit("todo"));
        String todo = output();
        assertTrue(todo.contains("고칠 것 2개") && todo.contains("장애 원인 분석 (incident-analysis) — 틀림 1, 별로 1"), todo);
        assertTrue(todo.contains("틀림: 캐시가 아니라 락이 원인"), todo);

        captured.reset();
        assertEquals(0, kit("recap"));
        assertTrue(output().contains("[팀 AI 키트] 고칠 것 2개: 장애 원인 분석(틀림 1, 별로 1)"), "사용 기록이 없어도 고칠 것은 알림: " + output());

        captured.reset();
        assertEquals(0, kit("todo", "--done", "incident-analysis"));
        assertTrue(output().contains("완료로 표시했습니다: 장애 원인 분석 2건"), output());
        captured.reset();
        assertEquals(0, kit("todo"));
        assertTrue(output().contains("고칠 것이 없습니다"), output());
        assertTrue(new String(Files.readAllBytes(home.resolve(".kit/ratings.json")), StandardCharsets.UTF_8).contains("락이 원인"),
                "평가 기록은 지우지 않음");
    }

    @Test
    void 사용_기록이_없으면_요약을_내지_않는다() {
        assertEquals(0, kit("install"));
        captured.reset();
        assertEquals(0, kit("sync", "--quiet"));
        assertFalse(output().contains("지난 7일"), output());
        assertEquals(0, kit("rate", "incident-analysis", "별로"));
        assertTrue(output().contains("별로"), "기록 없는 도구에서도 남김: " + output());
    }

    @Test
    void export_builds_web_bundles_and_reports_changed_skills() throws Exception {
        assertEquals(0, kit("install"));
        Path out = tmp.resolve("export");
        assertEquals(0, kit("export", "--out", out.toString()));
        assertTrue(output().contains("새로 올리기"), output());
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(out.resolve("claude-web/incident-analysis.zip").toFile())) {
            assertTrue(z.getEntry("incident-analysis/SKILL.md") != null, "claude.ai 업로드 형식: 스킬 폴더째 zip");
        }
        String ins = new String(Files.readAllBytes(out.resolve("chatgpt/incident-analysis/instructions.md")), StandardCharsets.UTF_8);
        assertTrue(ins.contains("웹에서 쓸 때의 규칙") && ins.contains("코드 실행"), ins);
        assertFalse(ins.startsWith("---"), "frontmatter는 뺌");
        assertTrue(Files.exists(out.resolve("gemini/incident-analysis/files/SKILL.md")));
        assertTrue(Files.exists(out.resolve("gemini/incident-analysis/올리는법.txt")));

        captured.reset();
        assertEquals(0, kit("export", "--out", out.toString()));
        assertTrue(output().contains("바뀐 스킬이 없습니다"), output());

        Path skillMd = home.resolve(".kit/repo/kit/skills/incident-analysis/SKILL.md");
        Files.write(skillMd, (new String(Files.readAllBytes(skillMd), StandardCharsets.UTF_8) + "\n추가 규칙\n").getBytes(StandardCharsets.UTF_8));
        captured.reset();
        assertEquals(0, kit("export", "--out", out.toString(), "--tools", "chatgpt"));
        assertTrue(output().contains("바뀜 → 다시 올리기"), output());
        assertFalse(output().contains("claude.ai"), "고른 도구만");
    }

    @Test
    void self_update_copies_prebuilt_dist_jar_without_building() throws IOException {
        kit.core.KitEnv env = new kit.core.KitEnv(home, "x");
        write(env.repoDir().resolve("dist/kit.jar"), "new-jar");
        write(env.repoDir().resolve("cli/kit"), "#!/bin/sh");
        write(env.kitDir().resolve("bin/kit.jar"), "old-jar");

        assertEquals(null, kit.core.SelfUpdate.now(env));
        assertEquals("new-jar", new String(Files.readAllBytes(env.kitDir().resolve("bin/kit.jar")), StandardCharsets.UTF_8));
        assertTrue(Files.isExecutable(env.kitDir().resolve("bin/kit")));
        assertFalse(Files.exists(env.kitDir().resolve("self-update.log")), "빌드하지 않음");
    }

    @Test
    void gemini_gets_skills_and_copied_context_in_its_own_folder() throws IOException {
        Files.createDirectories(home.resolve(".gemini"));
        assertEquals(0, kit("install", "--tools", "gemini"));
        assertTrue(Files.exists(home.resolve(".gemini/skills/incident-analysis/SKILL.md")));
        String ctx = new String(Files.readAllBytes(home.resolve(".gemini/GEMINI.md")), StandardCharsets.UTF_8);
        assertTrue(ctx.contains("team-ai-kit") || ctx.contains("팀"), ctx);
        assertFalse(Files.exists(home.resolve(".agents/skills")), "Codex 폴더는 건드리지 않음");
        assertEquals(0, kit("uninstall"));
        assertFalse(Files.exists(home.resolve(".gemini/skills/incident-analysis")));
    }

    @Test
    void sync_installs_to_ai_tool_added_later_but_not_to_one_left_out_on_purpose() throws IOException {
        Files.createDirectories(home.resolve(".codex"));
        assertEquals(0, kit("install", "--tools", "claude"));          // Codex는 일부러 뺌
        Files.createDirectories(home.resolve(".gemini"));               // 나중에 Gemini CLI 설치
        captured.reset();
        assertEquals(0, kit("sync"));
        assertTrue(output().contains("새로 찾은 AI 도구에도 설치: Gemini CLI"), output());
        assertTrue(Files.exists(home.resolve(".gemini/skills/incident-analysis/SKILL.md")));
        assertFalse(Files.exists(home.resolve(".agents/skills")), "일부러 뺀 Codex는 건너뜀");
        assertTrue(LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).tools.containsKey("gemini"));
        captured.reset();
        assertEquals(0, kit("sync"));
        assertFalse(output().contains("새로 찾은"), "두 번째부터는 조용히");
    }

    @Test
    void antigravity_shares_gemini_rules_without_duplicating_and_gets_its_own_skills_folder() throws IOException {
        Files.createDirectories(home.resolve(".gemini/config"));   // Antigravity 2.0 (그리고 ~/.gemini 가 있으니 Gemini CLI도 감지)
        assertEquals(0, kit("install"));
        assertTrue(Files.exists(home.resolve(".gemini/config/skills/incident-analysis/SKILL.md")), "Antigravity 스킬 폴더");
        assertTrue(Files.exists(home.resolve(".gemini/skills/incident-analysis/SKILL.md")), "Gemini CLI 스킬 폴더");
        String rules = new String(Files.readAllBytes(home.resolve(".gemini/GEMINI.md")), StandardCharsets.UTF_8);
        String marker = rules.split("\n")[0];
        assertEquals(rules.indexOf(marker), rules.lastIndexOf(marker), "공통 원칙은 한 번만: " + rules.substring(0, Math.min(200, rules.length())));
        assertEquals(0, kit("uninstall"));
        assertFalse(Files.exists(home.resolve(".gemini/config/skills/incident-analysis")));
        Path gm = home.resolve(".gemini/GEMINI.md");
        assertTrue(!Files.exists(gm) || !new String(Files.readAllBytes(gm), StandardCharsets.UTF_8).contains("팀"), "키트가 만든 파일은 지워지거나 구역이 빠짐");
    }

    @Test
    void only_selected_tool_is_installed() {
        assertEquals(0, kit("install", "--tools", "claude"));
        assertTrue(Files.exists(home.resolve(".claude/skills/incident-analysis")));
        assertFalse(Files.exists(home.resolve(".agents/skills")));
    }

    @Test
    void auto_on_adds_only_kit_hooks_and_off_removes_only_them() throws IOException {
        Path settings = home.resolve(".claude/settings.json");
        write(settings, "{\"theme\":\"dark\",\"hooks\":{\"PostToolUse\":[{\"matcher\":\"Write\",\"hooks\":[{\"type\":\"command\",\"command\":\"echo mine\"}]}]}}");

        assertEquals(0, kit("auto", "on"));
        String on = ManagedBlock.read(settings);
        assertTrue(on.contains("\"theme\" : \"dark\""), "다른 설정 유지");
        assertTrue(on.contains("echo mine"), "직접 만든 훅 유지");
        assertTrue(on.contains("\"SessionStart\"") && on.contains("\"matcher\" : \"startup\"") && on.contains("sync --quiet --if-older-than 6h"));
        assertTrue(on.contains("\"matcher\" : \"Skill\"") && on.contains("\"UserPromptExpansion\"") && on.contains("track --tool claude"));
        assertTrue(on.contains("\"UserPromptSubmit\"") && on.contains("recap --hook") && on.contains("-mmin -" + kit.command.RecapCommand.EVERY_HOURS * 60),
                "대화 중 요약 훅: " + on);
        assertTrue(Files.exists(home.resolve(".claude/settings.json.kit-backup")));
        assertEquals(0, kit("auto", "on"));
        String twice = ManagedBlock.read(settings);
        assertEquals(twice.indexOf("sync --quiet"), twice.lastIndexOf("sync --quiet"), "두 번 켜도 훅은 하나");
        assertTrue(new kit.core.ClaudeHooks(new kit.core.KitEnv(home, "x")).enabled());

        assertEquals(0, kit("auto", "off"));
        String off = ManagedBlock.read(settings);
        assertFalse(off.contains(".kit/bin/kit"));
        assertTrue(off.contains("echo mine") && off.contains("\"theme\" : \"dark\""));
        assertFalse(off.contains("SessionStart"), "비게 된 이벤트는 정리");
    }

    @Test
    void 옛_버전에서_켠_훅은_sync_때_새_훅이_더해진다() throws IOException {
        assertEquals(0, kit("install"));
        Path settings = home.resolve(".claude/settings.json");
        String kitBin = home.resolve(".kit/bin/kit").toString().replace('\\', '/');
        write(settings, "{\"hooks\":{"
                + "\"SessionStart\":[{\"matcher\":\"startup\",\"hooks\":[{\"type\":\"command\",\"command\":\"'" + kitBin + "' sync --quiet\"}]}],"
                + "\"PostToolUse\":[{\"matcher\":\"Skill\",\"hooks\":[{\"type\":\"command\",\"command\":\"'" + kitBin + "' track\"}]}]}}");
        assertEquals(0, kit("sync"));
        String after = ManagedBlock.read(settings);
        assertTrue(after.contains("\"UserPromptSubmit\"") && after.contains("recap --hook"), after);
        assertTrue(after.contains("hello --auto") && after.contains("grep -qsE"), "세션 시작 알림 훅도 더해짐 (설정 없는 프로젝트는 셸에서 바로 끝냄): " + after);
        assertEquals(after.indexOf("sync --quiet"), after.lastIndexOf("sync --quiet"), "옛 훅은 바뀌고 겹치지 않음");

        write(settings, "{\"theme\":\"dark\"}");
        assertEquals(0, kit("sync"));
        assertFalse(ManagedBlock.read(settings).contains("UserPromptSubmit"), "auto 를 안 켠 사람은 건드리지 않음");
    }

    @Test
    void 업데이트로_바뀐_새_kit은_after_update로_훅을_바로_갱신한다() throws IOException {
        assertEquals(0, kit("install"));
        Path settings = home.resolve(".claude/settings.json");
        String kitBin = home.resolve(".kit/bin/kit").toString().replace('\\', '/');
        write(settings, "{\"hooks\":{"
                + "\"SessionStart\":[{\"matcher\":\"startup\",\"hooks\":[{\"type\":\"command\",\"command\":\"'" + kitBin + "' sync --quiet\"}]}],"
                + "\"PostToolUse\":[{\"matcher\":\"Skill\",\"hooks\":[{\"type\":\"command\",\"command\":\"'" + kitBin + "' track\"}]}]}}");
        assertEquals(0, kit("sync", "--after-update", "--quiet"));
        assertTrue(ManagedBlock.read(settings).contains("hello --auto"), "업데이트 직후 새 kit이 세션 시작 훅을 넣음");

        write(settings, "{\"theme\":\"dark\"}");
        assertEquals(0, kit("sync", "--after-update", "--quiet"));
        assertFalse(ManagedBlock.read(settings).contains("hello --auto"), "auto 를 안 켠 사람은 건드리지 않음");
    }

    static String gitRun(Path dir, String... args) throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<String>(java.util.Arrays.asList("git", "-c", "user.name=t", "-c", "user.email=t@t"));
        cmd.addAll(java.util.Arrays.asList(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = p.getInputStream().read(buf)) > 0) {
            b.write(buf, 0, n);
        }
        String out = new String(b.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
        assertEquals(0, p.waitFor(), out);
        return out;
    }

    @Test
    void 팀_AGENTS에_KIT_REVIEW가_있으면_푸시_자동_리뷰_훅을_넣고_다른_훅은_건드리지_않는다() throws Exception {
        Path repo = Files.createDirectories(home.resolve("proj"));
        gitRun(repo, "init", "-q");
        assertEquals(0, kit("review", "--auto", "--project", repo.toString()));
        assertFalse(Files.exists(repo.resolve(".git/hooks/pre-push")), "KIT_REVIEW 없으면 안 넣음");

        write(repo.resolve("AGENTS.md"), "# 팀 규칙\nKIT_REVIEW=push\n");
        assertEquals(0, kit("review", "--auto", "--project", repo.toString()));
        assertTrue(output().contains("자동 코드 리뷰가 켜졌어요"), output());
        String hook = new String(Files.readAllBytes(repo.resolve(".git/hooks/pre-push")), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(hook.contains("review --from-hook") && hook.contains("exit 0"), "푸시를 막지 않는 훅");

        assertEquals(0, kit("review", "--uninstall", "--project", repo.toString()));
        assertFalse(Files.exists(repo.resolve(".git/hooks/pre-push")));
        assertEquals(0, kit("review", "--auto", "--project", repo.toString()));
        assertFalse(Files.exists(repo.resolve(".git/hooks/pre-push")), "사람이 끈 저장소는 세션을 열어도 다시 안 켬");

        write(repo.resolve(".git/hooks/pre-push"), "#!/bin/sh\nnpm test\n");
        assertEquals(1, kit("review", "--install", "--project", repo.toString()));
        assertTrue(output().contains("다른 pre-push 훅"), output());
        assertTrue(new String(Files.readAllBytes(repo.resolve(".git/hooks/pre-push")), java.nio.charset.StandardCharsets.UTF_8).contains("npm test"), "기존 훅 보존");
    }

    @Test
    void 푸시_리뷰는_바뀐_커밋만_뒤에서_리뷰하고_문제는_다음_대화에_한_번만_알린다() throws Exception {
        Path repo = Files.createDirectories(home.resolve("app"));
        gitRun(repo, "init", "-q", "-b", "main");
        write(repo.resolve("A.java"), "class A {}\n");
        gitRun(repo, "add", "-A");
        gitRun(repo, "commit", "-qm", "init");
        String base = gitRun(repo, "rev-parse", "HEAD");
        write(repo.resolve("B.java"), "class B {}\n");
        gitRun(repo, "add", "-A");
        gitRun(repo, "commit", "-qm", "b");
        String head = gitRun(repo, "rev-parse", "HEAD");

        assertEquals(0, kit("review", "--dry-run", "--run", base + ".." + head, "--project", repo.toString()));
        Path reviews = home.resolve(".kit/reviews");
        String log = new String(Files.readAllBytes(reviews.resolve("review.log")), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(log.contains("리뷰 끝: 문제 0건"), log);
        try (java.util.stream.Stream<Path> s = Files.list(reviews)) {
            String doc = new String(Files.readAllBytes(s.filter(f -> f.toString().endsWith(".md")).findFirst().get()), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(doc.contains("범위 " + base + ".." + head) && doc.contains("+class B {}") && doc.contains("1줄"), "diff를 직접 넣어 AI가 다시 뽑지 않게: " + doc);
        }
        assertEquals(0, kit("review", "--dry-run", "--run", base + ".." + head, "--project", repo.toString()));
        assertEquals(1, Files.readAllLines(reviews.resolve("seen")).size(), "같은 커밋은 다시 리뷰 안 함");

        write(repo.resolve("README.md"), "# 문서만\n");
        gitRun(repo, "add", "-A");
        gitRun(repo, "commit", "-qm", "docs");
        assertEquals(0, kit("review", "--dry-run", "--run", head + ".." + gitRun(repo, "rev-parse", "HEAD"), "--project", repo.toString()));
        assertEquals(1, Files.readAllLines(reviews.resolve("seen")).size(), "문서만 바뀐 푸시는 AI를 부르지 않음");

        write(reviews.resolve("pending"), "[팀 AI 키트] 푸시 자동 리뷰(app, main): 확인된 문제 2건.\n");
        assertEquals(0, kit("review", "--notes"));
        assertTrue(output().contains("확인된 문제 2건"), output());
        captured.reset();
        assertEquals(0, kit("review", "--notes"));
        assertFalse(output().contains("확인된 문제 2건"), "한 번만 알림");

        assertEquals(4, kit.command.ReviewCommandTestHook.issues("…\nKIT_REVIEW_ISSUES=4"));
        assertEquals(-1, kit.command.ReviewCommandTestHook.issues("형식 없는 답"));
        assertEquals(12, kit.command.ReviewCommandTestHook.changedLines(" 2 files changed, 10 insertions(+), 2 deletions(-)"));
    }

    @Test
    void 승인한_팀_규칙은_AGENTS의_규칙_절_끝에_한_번만_들어간다() throws Exception {
        Path repo = Files.createDirectories(home.resolve("team"));
        gitRun(repo, "init", "-q");
        write(repo.resolve("AGENTS.md"), "# 주문\n\n## 팀 규칙\n- 응답은 ApiResponse로 감싼다\n\n## 구성\n- MySQL\n");
        assertEquals(0, kit("rule", "--add", "예외를 catch해서 삼키지 않는다", "--why", "실패가 성공으로 응답됨", "--project", repo.toString()));
        java.util.List<String> lines = Files.readAllLines(repo.resolve("AGENTS.md"));
        assertEquals("- 예외를 catch해서 삼키지 않는다 (이유: 실패가 성공으로 응답됨)", lines.get(4), "규칙 절 마지막 줄 다음");
        assertEquals("## 구성", lines.get(6), "다른 절은 그대로");
        assertTrue(output().contains("AGENTS.md:5"), output());

        captured.reset();
        assertEquals(0, kit("rule", "--add", "- 예외를 catch 해서 삼키지 않는다.", "--project", repo.toString()));
        assertTrue(output().contains("이미 있는 규칙"), "띄어쓰기·마침표만 다른 같은 규칙은 다시 안 넣음");
        assertEquals(lines.size(), Files.readAllLines(repo.resolve("AGENTS.md")).size());

        Path bare = Files.createDirectories(home.resolve("bare"));
        gitRun(bare, "init", "-q");
        write(bare.resolve("CLAUDE.md"), "# 프로젝트\n설명\n");
        assertEquals(0, kit("rule", "--add", "DTO는 record로 만든다", "--project", bare.toString()));
        String c = new String(Files.readAllBytes(bare.resolve("CLAUDE.md")), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(c.endsWith("## 팀 규칙\n- DTO는 record로 만든다\n"), "AGENTS.md 없고 규칙 절도 없으면 CLAUDE.md 끝에 절을 만듦: " + c);
        assertFalse(Files.exists(bare.resolve("AGENTS.md")));
    }

    @Test
    void track_records_skill_use_silently_and_ignores_non_team_commands() throws IOException {
        assertEquals(0, kit("install"));
        java.io.InputStream realIn = System.in;
        try {
            track("{\"session_id\":\"s1\",\"tool_name\":\"Skill\",\"tool_input\":{\"skill\":\"incident-analysis\"}}");
            track("{\"session_id\":\"s2\",\"command_name\":\"incident-analysis\"}");
            track("{\"session_id\":\"s3\",\"command_name\":\"help\"}");
            track("this is not json");
            track("{\"session_id\":\"s4\",\"cwd\":\"/tmp/kit-eval-abc\",\"tool_name\":\"Skill\",\"tool_input\":{\"skill\":\"incident-analysis\"}}");
        } finally {
            System.setIn(realIn);
        }
        java.util.List<String> lines = Files.readAllLines(home.resolve(".kit/usage.jsonl"), StandardCharsets.UTF_8);
        assertEquals(2, lines.size(), "팀 스킬 사용만 기록, /help·깨진 입력·eval 세션은 무시");
        assertTrue(lines.get(0).contains("\"via\":\"ai\"") && lines.get(1).contains("\"via\":\"slash\""));
        assertEquals(Integer.valueOf(2), new kit.core.Usage(new kit.core.KitEnv(home, "x")).counts(30).get("incident-analysis"));
    }

    private void track(String json) {
        System.setIn(new java.io.ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(0, kit("track", "--tool", "claude"));
    }

    @Test
    void pin_switches_to_the_requested_tag_and_keeps_it_on_sync() throws IOException {
        assertEquals(0, kit("install"));
        write(origin.resolve("kit/context/AGENTS.md"), "# 새 버전 지침\n");
        commitAndTag("v0.2.0");
        assertEquals(0, kit("sync"));
        assertEquals("v0.2.0", LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).version);

        assertEquals(0, kit("pin", "v0.1.0"));
        assertEquals(0, kit("sync"));

        LockFile lock = LockFile.readOrNull(home.resolve(".kit/kit.lock.json"));
        assertEquals("v0.1.0", lock.version);
        assertEquals("v0.1.0", lock.pinned);
        assertTrue(ManagedBlock.read(home.resolve(".codex/AGENTS.md")).contains("운영에는 읽기만 한다"));
    }

    @Test
    void rollback_pins_previous_version_and_unpin_returns_to_latest() throws IOException {
        assertEquals(0, kit("install"));
        write(origin.resolve("kit/skills/query-analysis/SKILL.md"), "---\nname: query-analysis\ndescription: test\n---\n");
        commitAndTag("v0.2.0");
        assertEquals(0, kit("sync"));
        LockFile lock = LockFile.readOrNull(home.resolve(".kit/kit.lock.json"));
        assertEquals("v0.2.0", lock.version);
        assertEquals("v0.1.0", lock.previous);

        assertEquals(0, kit("rollback"));
        lock = LockFile.readOrNull(home.resolve(".kit/kit.lock.json"));
        assertEquals("v0.1.0", lock.version);
        assertEquals("v0.1.0", lock.pinned);
        assertFalse(Files.exists(home.resolve(".claude/skills/query-analysis"), java.nio.file.LinkOption.NOFOLLOW_LINKS));

        assertEquals(0, kit("sync"));
        assertEquals("v0.1.0", LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).version, "고정 중에는 sync해도 그대로");

        assertEquals(0, kit("unpin"));
        lock = LockFile.readOrNull(home.resolve(".kit/kit.lock.json"));
        assertEquals("v0.2.0", lock.version);
        assertEquals(null, lock.pinned);
        assertEquals(1, kit("pin", "v9.9.9"), "없는 버전은 고정 불가");
    }

    @Test
    void quiet_sync_prints_one_line_only_when_updated_and_respects_interval() throws IOException {
        assertEquals(0, kit("install"));
        captured.reset();
        assertEquals(0, kit("sync", "--quiet"));
        assertEquals("", output().trim(), "바뀐 게 없으면 아무것도 출력하지 않음 (AI 맥락 오염 방지)");

        write(origin.resolve("kit/skills/query-analysis/SKILL.md"), "---\nname: query-analysis\ndescription: test\n---\n");
        commitAndTag("v0.2.0");
        captured.reset();
        assertEquals(0, kit("sync", "--quiet", "--if-older-than", "1h"));
        assertEquals("", output().trim(), "방금 확인했으면 1시간 안에는 확인하지 않음");

        captured.reset();
        assertEquals(0, kit("sync", "--quiet"));
        String out = output().trim();
        assertTrue(out.startsWith("[팀 AI 키트] v0.1.0 → v0.2.0 업데이트됨") && out.contains("새 스킬: query-analysis"), out);
        assertEquals(1, out.split("\\R").length, "한 줄만");
    }

    @Test
    void 예약_작업_업데이트는_조용히_받고_다음_Claude_세션에_알린다() throws IOException {
        assertEquals(0, kit("install"));
        write(origin.resolve("kit/skills/query-analysis/SKILL.md"), "---\nname: query-analysis\ndescription: test\n---\n");
        commitAndTag("v0.2.0");

        captured.reset();
        assertEquals(0, kit("sync", "--background"));
        assertEquals("", output().trim(), "예약 작업은 아무것도 출력하지 않음");
        assertEquals("v0.2.0", LockFile.readOrNull(home.resolve(".kit/kit.lock.json")).version, "업데이트는 받음");
        assertTrue(Files.exists(home.resolve(".kit/update-notice.txt")));

        captured.reset();
        assertEquals(0, kit("sync", "--quiet"));
        assertTrue(output().contains("[팀 AI 키트] v0.1.0 → v0.2.0 업데이트됨"), "Claude 세션 훅이 대신 알림: " + output());
        assertFalse(Files.exists(home.resolve(".kit/update-notice.txt")), "한 번 알리면 지움");

        // Codex·Gemini: 세션마다 읽는 지침 파일에 하루 동안 알림을 붙인다
        String codex = ManagedBlock.read(home.resolve(".codex/AGENTS.md"));
        assertTrue(codex.contains("## 키트 업데이트 알림") && codex.contains("v0.1.0 → v0.2.0 업데이트됨"), codex);
        assertFalse(ManagedBlock.read(home.resolve(".claude/CLAUDE.md")).contains("키트 업데이트 알림"), "Claude는 훅이 알림");
        Path notice = home.resolve(".kit/update-notice-tools.txt");
        String saved = new String(Files.readAllBytes(notice), StandardCharsets.UTF_8);
        write(notice, java.time.Instant.now().minusSeconds(60) + saved.substring(saved.indexOf('\n')));
        assertEquals(0, kit("sync", "--quiet"));
        assertFalse(ManagedBlock.read(home.resolve(".codex/AGENTS.md")).contains("키트 업데이트 알림"), "하루 지나면 다음 확인 때 빠짐");
        assertFalse(Files.exists(notice));
    }

    @Test
    void auto_on은_예약_작업도_등록하고_off는_지운다() throws IOException {
        assertEquals(0, kit("install"));
        assertEquals(0, kit("auto", "on"));
        kit.core.KitEnv env = new kit.core.KitEnv(home, "x");
        assertTrue(new kit.core.AutoSync(env).enabled(), output());
        Path plist = home.resolve("Library/LaunchAgents/" + kit.core.AutoSync.LABEL + ".plist");
        Path vbs = home.resolve(".kit/bin/kit-sync.vbs");
        if (kit.core.MacApp.isMac()) {
            String text = new String(Files.readAllBytes(plist), StandardCharsets.UTF_8);
            assertTrue(text.contains("sync --background --if-older-than 5h") && text.contains("<integer>21600</integer>"), text);
        } else if (kit.core.WindowsShortcut.isWindows()) {
            assertTrue(new String(Files.readAllBytes(vbs), StandardCharsets.UTF_16LE).contains("sync --background"));
        }
        captured.reset();
        assertEquals(0, kit("auto", "status"));
        assertTrue(output().contains("켜짐 (예약 작업"), output());

        assertEquals(0, kit("auto", "off"));
        assertFalse(new kit.core.AutoSync(env).enabled());
        assertFalse(Files.exists(plist) || Files.exists(vbs), "예약 작업 파일도 지움");

        // 옛 버전에서 훅만 켠 사람: 다음 sync 때 예약 작업이 더해진다
        new kit.core.ClaudeHooks(env).enable();
        assertEquals(0, kit("sync"));
        assertTrue(new kit.core.AutoSync(env).enabled(), "훅을 켠 사람에게는 예약 작업도");
        assertEquals(0, kit("uninstall"));
        assertFalse(new kit.core.AutoSync(env).enabled(), "제거하면 예약 작업도 지움");
    }

    @Test
    void disabled_skill_is_removed_and_stays_off_after_sync() throws IOException {
        assertEquals(0, kit("install"));
        Path link = home.resolve(".claude/skills/incident-analysis");

        assertEquals(0, kit("skill", "disable", "incident-analysis"));
        assertFalse(Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertEquals(0, kit("sync"));
        assertFalse(Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS), "sync 해도 꺼 둔 스킬은 다시 생기지 않음");

        assertEquals(0, kit("skill", "enable", "incident-analysis"));
        assertTrue(installed(link));
        assertEquals(1, kit("skill", "disable", "no-such-skill"));
    }

    @Test
    void 꺼_둔_스킬은_업데이트해도_새_스킬로_보여_주지_않는다() throws IOException {
        assertEquals(0, kit("install"));
        assertEquals(0, kit("skill", "disable", "incident-analysis"));
        write(origin.resolve("kit/skills/incident-analysis/SKILL.md"), "---\nname: incident-analysis\ndescription: test v2\n---\n");
        write(origin.resolve("kit/skills/query-analysis/SKILL.md"), "---\nname: query-analysis\ndescription: test\n---\n");
        commitAndTag("v0.2.0");

        assertEquals(0, kit("sync"));

        String out = output();
        assertTrue(out.contains("새 스킬: query-analysis"), out);
        assertFalse(out.contains("새 스킬: incident-analysis") || out.contains(", incident-analysis"), "꺼 둔 스킬은 새 스킬이 아님");
        assertFalse(out.contains("바뀐 스킬: incident-analysis"), "꺼 둔 스킬은 바뀐 스킬로도 안 보여 줌");
    }

    @Test
    void ui_server_requires_token_and_serves_state_and_toggles() throws Exception {
        assertEquals(0, kit("install"));
        kit.ui.UiServer server = new kit.ui.UiServer(new kit.core.KitEnv(home, origin.toString()));
        int port = server.start(0);
        try {
            String base = "http://127.0.0.1:" + port;
            assertEquals(403, http("GET", base + "/?t=wrong", null, null).code);
            assertEquals(403, http("GET", base + "/api/state", null, null).code);

            Http page = http("GET", base + "/?t=" + server.token(), null, null);
            assertEquals(200, page.code);
            assertTrue(page.body.contains(server.token()) && page.body.contains("팀 AI 키트"));

            Http state = http("GET", base + "/api/state", server.token(), null);
            assertEquals(200, state.code);
            assertTrue(state.body.contains("\"version\":\"v0.1.0\""));
            assertTrue(state.body.contains("\"name\":\"incident-analysis\""));

            Http rate = http("POST", base + "/api/rate", server.token(), "session=abc12345&skill=incident-analysis&rating=wrong&note=%EC%9D%B8%EB%8D%B1%EC%8A%A4");
            assertEquals(200, rate.code);
            String ratings = ManagedBlock.read(home.resolve(".kit/ratings.json"));
            assertTrue(ratings.contains("\"rating\" : \"wrong\"") && ratings.contains("인덱스"));
            assertEquals(400, http("POST", base + "/api/rate", server.token(), "session=abc&rating=bogus").code);
            assertTrue(http("GET", base + "/api/state", server.token(), null).body.contains("결과가 틀림"), "AI 실수 노트에 나타남");

            Http off = http("POST", base + "/api/skill", server.token(), "name=incident-analysis&on=false");
            assertEquals(200, off.code);
            assertTrue(off.body.contains("껐습니다"));
            assertFalse(Files.exists(home.resolve(".claude/skills/incident-analysis"), java.nio.file.LinkOption.NOFOLLOW_LINKS));

            assertEquals(0, kit("skill", "enable", "incident-analysis"));
            Http preview = http("POST", base + "/api/uninstall", server.token(), "mode=preview");
            assertTrue(preview.body.contains("미리보기"), preview.body);
            assertTrue(Files.exists(home.resolve(".claude/skills/incident-analysis"), java.nio.file.LinkOption.NOFOLLOW_LINKS), "미리보기는 아무것도 안 지움");
            assertEquals(400, http("POST", base + "/api/uninstall", server.token(), "mode=bogus").code);
            Http removed = http("POST", base + "/api/uninstall", server.token(), "mode=remove");
            assertTrue(removed.body.contains("완료"), removed.body);
            assertFalse(Files.exists(home.resolve(".claude/skills/incident-analysis"), java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertTrue(Files.exists(home.resolve(".kit/repo")), "remove는 ~/.kit 을 남김");
        } finally {
            server.stop();
        }
    }

    static final class Http {
        int code;
        String body;
    }

    private static Http http(String method, String url, String token, String form) throws IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setRequestMethod(method);
        if (token != null) {
            c.setRequestProperty("X-Kit-Token", token);
        }
        if (form != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            c.getOutputStream().write(form.getBytes(StandardCharsets.UTF_8));
        }
        Http h = new Http();
        h.code = c.getResponseCode();
        java.io.InputStream in = h.code < 400 ? c.getInputStream() : c.getErrorStream();
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        if (in != null) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) != -1) {
                buf.write(b, 0, n);
            }
        }
        h.body = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        return h;
    }

    private void commitAndTag(String tag) throws IOException {
        git(origin, "add", "-A");
        git(origin, "commit", "--quiet", "-m", tag);
        git(origin, "tag", tag);
    }

    private static void git(Path dir, String... args) throws IOException {
        Git.runOrThrow(dir, args);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void 키트_저장소_주소를_GitHub_웹_주소로() {
        assertEquals("https://github.com/acme/ai-kit", Git.githubWebUrl("git@github.com:acme/ai-kit.git"));
        assertEquals("https://github.com/acme/ai-kit", Git.githubWebUrl("https://github.com/acme/ai-kit.git"));
        assertEquals("https://github.com/acme/ai-kit", Git.githubWebUrl("https://github.com/acme/ai-kit/"));
        assertEquals("https://github.com/acme/ai-kit", Git.githubWebUrl("ssh://git@github.com/acme/ai-kit.git"));
        assertEquals(null, Git.githubWebUrl("https://gitlab.example.com/acme/ai-kit.git"));
        assertEquals(null, Git.githubWebUrl("/tmp/local/repo"));
        assertEquals(null, Git.githubWebUrl(null));
    }

    @Test
    void AI가_틀렸어요를_팀_저장소_이슈_양식으로() throws Exception {
        Path home = tmp.resolve("share-home");
        Path repo = home.resolve(".kit").resolve("repo");
        Files.createDirectories(repo);
        Git.runOrThrow(repo, "init", "-q");
        Git.runOrThrow(repo, "remote", "add", "origin", "git@github.com:acme/ai-kit.git");
        kit.core.KitEnv env = new kit.core.KitEnv(home, "unused");
        String url = kit.ui.UiServer.shareIssueUrl(env, "query-analysis", "인덱스가 아니라 통계 문제였음");
        assertTrue(url.startsWith("https://github.com/acme/ai-kit/issues/new?template=ai-wrong.yml"), url);
        assertTrue(url.contains("&skill=query-analysis"), url);
        assertTrue(url.contains("&truth=" + java.net.URLEncoder.encode("인덱스가 아니라 통계 문제였음", "UTF-8")), url);

        Git.runOrThrow(repo, "remote", "set-url", "origin", "https://gitlab.example.com/acme/ai-kit.git");
        assertEquals(null, kit.ui.UiServer.shareIssueUrl(env, "query-analysis", "x"), "GitHub가 아니면 공유 링크 없음");
    }

    @Test
    void 지침_모드는_기본이_가벼운_모드이고_full로_바꾸면_부가_지침이_연결된다() throws Exception {
        assertEquals(0, kit("install"));
        assertFalse(ManagedBlock.read(home.resolve(".claude/CLAUDE.md")).contains("AGENTS-light.md"), "모드 파일이 없는 옛 버전은 기본 지침만");

        write(origin.resolve("kit/context/AGENTS-light.md"), "# 가벼운 모드\n- 머리말을 붙이지 않는다\n");
        write(origin.resolve("kit/context/AGENTS-full.md"), "# 전체 모드\n- 머리말을 붙인다\n");
        commitAndTag("v0.2.0");
        assertEquals(0, kit("sync"));
        Path claude = home.resolve(".claude/CLAUDE.md");
        Path codex = home.resolve(".codex/AGENTS.md");
        assertTrue(ManagedBlock.read(claude).contains("@" + home.resolve(".kit/repo/kit/context/AGENTS-light.md")), "업데이트하면 기존 사용자도 가벼운 모드");
        assertTrue(ManagedBlock.read(codex).contains("머리말을 붙이지 않는다"));
        assertTrue(ManagedBlock.read(codex).contains("운영에는 읽기만 한다"), "기본 원칙은 그대로");

        assertEquals(0, kit("mode", "full"));
        assertTrue(ManagedBlock.read(claude).contains("AGENTS-full.md"));
        assertFalse(ManagedBlock.read(claude).contains("AGENTS-light.md"));
        assertTrue(ManagedBlock.read(codex).contains("머리말을 붙인다"));
        assertFalse(ManagedBlock.read(codex).contains("머리말을 붙이지 않는다"));
        assertEquals(0, kit("sync"));
        assertTrue(ManagedBlock.read(claude).contains("AGENTS-full.md"), "업데이트해도 고른 모드 유지");

        captured.reset();
        assertEquals(0, kit("mode"));
        assertTrue(output().contains("지침 모드: full"), output());
        assertEquals(2, kit("mode", "heavy"));
        assertEquals(0, kit("mode", "light"));
        assertTrue(ManagedBlock.read(claude).contains("AGENTS-light.md"));
        captured.reset();
        assertEquals(0, kit("doctor"));
        assertTrue(output().contains("지침 모드: light"), output());
    }

    /** 워크스페이스 세션 하나와 그 worktree를 만든다 (화면이 만드는 것과 같은 위치·상태 파일) */
    private Path sessionWorktree(Path repo, String id, String task) throws Exception {
        Path wt = home.resolve(".kit/workspace/worktrees/" + id);
        Files.createDirectories(wt.getParent());
        gitRun(repo, "worktree", "add", "-q", "-b", "kit/" + id, wt.toString(), "HEAD");
        String q = "\"";
        write(home.resolve(".kit/workspace/" + id + ".config.json"), "{" + q + "id" + q + ":" + q + id + q + "," + q + "task" + q + ":" + q + task + q + "}");
        write(home.resolve(".kit/workspace/" + id + ".state.json"), "{" + q + "status" + q + ":" + q + "complete" + q + ","
                + q + "worktree" + q + ":" + new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(wt.toString()) + "," + q + "repoRoot" + q + ":" + new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(repo.toString())
                + "," + q + "wtBranch" + q + ":" + q + "kit/" + id + q + "}");
        return wt;
    }

    private static java.util.Set<String> tree(Path root) throws IOException {
        java.util.Set<String> out = new java.util.TreeSet<String>();
        try (java.util.stream.Stream<Path> s = Files.walk(root)) {
            s.forEach(p -> out.add(root.relativize(p).toString()));
        }
        return out;
    }

    private Path gitRepoWithCommit(String name) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(kit.core.Git.available(), "git 없음");
        Path repo = Files.createDirectories(home.resolve(name));
        gitRun(repo, "init", "-q");
        gitRun(repo, "config", "user.email", "t@example.com");
        gitRun(repo, "config", "user.name", "t");
        gitRun(repo, "config", "commit.gpgsign", "false");
        write(repo.resolve("A.java"), "class A {}\n");
        gitRun(repo, "add", "-A");
        gitRun(repo, "commit", "-q", "-m", "init");
        return repo;
    }

    @Test
    void 완전_삭제는_커밋_안_한_코드가_있는_세션_worktree가_있으면_아무것도_지우지_않는다() throws Exception {
        assertEquals(0, kit("install"));
        Path repo = gitRepoWithCommit("shop");
        Path clean = sessionWorktree(repo, "ws-20261230-100000-aaaa", "정리된 세션");
        Path dirty = sessionWorktree(repo, "ws-20261230-100000-bbbb", "작업 중 세션");
        write(dirty.resolve("B.java"), "class B {}\n");

        assertEquals(0, kit("uninstall", "--dry-run"));
        assertTrue(output().contains("세션 worktree 2개는 그대로 둬요"), output());

        captured.reset();
        assertEquals(0, kit("uninstall", "--purge", "--dry-run"));
        assertTrue(output().contains("세션 worktree 정리 " + clean), output());
        assertTrue(output().contains("커밋 안 한 변경이 있는 세션 worktree: " + dirty + " (작업 중 세션)"), output());
        assertTrue(output().contains("완전 삭제가 멈춰요"), output());

        java.util.Set<String> before = tree(home);
        captured.reset();
        assertEquals(1, kit("uninstall", "--purge"));
        assertTrue(output().contains("아무것도 지우지 않았습니다"), output());
        assertTrue(Files.exists(dirty.resolve("B.java")), "작업 중 코드는 그대로");
        assertEquals(before, tree(home), "설치·지침·스킬·기록 어느 파일도 지우지 않음");
    }

    @Test
    void 키트_삭제용_worktree_정리는_원래_저장소의_기록을_떼고_브랜치는_남긴다() throws Exception {
        Path repo = gitRepoWithCommit("shop");
        Path wt = sessionWorktree(repo, "ws-20261230-100000-cccc", "끝난 세션");
        Path gone = sessionWorktree(repo, "ws-20261230-100000-dddd", "폴더가 먼저 지워진 세션");
        try (java.util.stream.Stream<Path> walk = Files.walk(gone)) {   // 사람이 폴더만 지운 경우
            for (Path p : (Iterable<Path>) walk.sorted(java.util.Comparator.reverseOrder())::iterator) {
                p.toFile().setWritable(true);
                Files.delete(p);
            }
        }

        java.util.List<kit.ui.WorkspaceWorktrees.Tree> trees = kit.ui.WorkspaceWorktrees.scan(new kit.core.KitEnv(home, "unused"));
        assertEquals(2, trees.size());
        for (kit.ui.WorkspaceWorktrees.Tree t : trees) {
            assertFalse(t.dirty);
            org.junit.jupiter.api.Assertions.assertNull(kit.ui.WorkspaceWorktrees.remove(t), t.worktree.toString());
        }
        assertFalse(Files.exists(wt), "worktree 폴더를 git으로 뗌");
        String list = gitRun(repo, "worktree", "list");
        assertFalse(list.contains("cccc") || list.contains("dddd"), "원래 저장소에 죽은 worktree 기록이 남지 않음: " + list);
        assertTrue(gitRun(repo, "branch", "--list", "kit/*").contains("kit/ws-20261230-100000-cccc"), "세션 브랜치(커밋)는 남김");
    }

    @Test
    void 완전_삭제는_키트_폴더와_PATH_줄까지_지우고_다른_줄은_남긴다() throws Exception {
        assertEquals(0, kit("install"));
        Path rc = home.resolve(".zshrc");
        write(rc, "export EDITOR=vim\n\nexport PATH=\"$HOME/.kit/bin:$PATH\"  # team-ai-kit\nalias ll='ls -al'\n");
        Files.write(home.resolve(".kit/error-archive.jsonl"), "{}\n".getBytes(StandardCharsets.UTF_8));
        write(home.resolve(".claude/CLAUDE.md.kit-backup"), "# 원래 지침\n");
        write(home.resolve(".claude/settings.json.kit-backup"), "{}\n");
        write(home.resolve(".claude/CLAUDE.md.before-korean-rule"), "# 내가 만든 백업\n");
        Path repo = Files.createDirectories(home.resolve("proj"));
        gitRun(repo, "init", "-q");
        assertEquals(0, kit("review", "--install", "--project", repo.toString()));
        Path other = Files.createDirectories(home.resolve("other"));
        gitRun(other, "init", "-q");
        write(other.resolve(".git/hooks/pre-push"), "#!/bin/sh\nnpm test\n");

        assertEquals(0, kit("uninstall", "--purge", "--dry-run"));
        assertTrue(output().contains("푸시 자동 리뷰 훅 삭제"), output());
        assertTrue(output().contains("PATH 등록 줄 삭제"), output());
        assertTrue(output().contains("키트 폴더 삭제"), output());
        assertTrue(output().contains("백업 삭제 " + home.resolve(".claude/CLAUDE.md.kit-backup")), output());
        assertTrue(output().contains("제출 안 한 오류 1개"), output());
        assertTrue(Files.exists(home.resolve(".kit")), "미리보기는 아무것도 안 지움");
        assertTrue(Files.exists(home.resolve(".claude/CLAUDE.md.kit-backup")), "미리보기는 백업도 안 지움");
        assertTrue(new String(Files.readAllBytes(rc), StandardCharsets.UTF_8).contains("team-ai-kit"));

        assertEquals(0, kit("uninstall", "--purge"));
        assertFalse(Files.exists(home.resolve(".kit")));
        assertFalse(Files.exists(repo.resolve(".git/hooks/pre-push")), "저장소에 넣은 리뷰 훅도 지움");
        assertTrue(Files.exists(other.resolve(".git/hooks/pre-push")), "키트가 넣지 않은 훅은 그대로");
        assertFalse(Files.exists(home.resolve(".claude/skills/incident-analysis"), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertEquals("export EDITOR=vim\nalias ll='ls -al'\n", new String(Files.readAllBytes(rc), StandardCharsets.UTF_8));
        assertFalse(ManagedBlock.has(home.resolve(".claude/CLAUDE.md")));
        assertFalse(Files.exists(home.resolve(".claude/skills")), "비게 된 스킬 폴더도 남기지 않음");
        assertTrue(Files.isDirectory(home.resolve(".claude")), "도구 폴더 자체는 그대로");
        assertFalse(Files.exists(home.resolve(".claude/CLAUDE.md.kit-backup")), "키트가 만든 백업도 지움");
        assertFalse(Files.exists(home.resolve(".claude/settings.json.kit-backup")));
        assertTrue(Files.exists(home.resolve(".claude/CLAUDE.md.before-korean-rule")), "사람이 만든 백업은 그대로");
    }

    @Test
    void 완전_삭제는_시험용_바로가기만_지우고_실제_시작_메뉴는_건드리지_않는다() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(kit.core.WindowsShortcut.isWindows(), "Windows에서만");
        kit.core.WindowsShortcutTestHook.path(null);
        Path real = kit.core.WindowsShortcut.path();
        boolean realExisted = real != null && Files.exists(real);
        long realModified = realExisted ? Files.getLastModifiedTime(real).toMillis() : -1;
        Path fake = tmp.resolve("start-menu").resolve(kit.core.WindowsShortcut.NAME);
        kit.core.WindowsShortcutTestHook.path(fake);
        assertEquals(fake, kit.core.WindowsShortcut.path());
        write(fake, "가짜 바로가기");

        assertEquals(0, kit("install"));
        assertEquals(0, kit("uninstall", "--purge"));
        assertTrue(output().contains("시작 메뉴 바로가기 삭제 " + fake), output());
        assertFalse(Files.exists(fake), "시험용 경로의 바로가기는 지움");
        if (real != null) {
            assertEquals(realExisted, Files.exists(real), "실제 시작 메뉴 바로가기는 그대로");
            if (realExisted) {
                assertEquals(realModified, Files.getLastModifiedTime(real).toMillis());
            }
        }
    }

    @Test
    void 가짜_홈에_설치하고_지워도_실제_시작_메뉴_바로가기는_그대로다() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(kit.core.WindowsShortcut.isWindows(), "Windows에서만");
        kit.core.WindowsShortcutTestHook.path(null);   // 시험용 경로 없이: 가짜 홈 검사만으로 막혀야 한다
        Path real = kit.core.WindowsShortcut.path();
        org.junit.jupiter.api.Assumptions.assumeTrue(real != null, "APPDATA 없음");
        boolean realExisted = Files.exists(real);
        long realModified = realExisted ? Files.getLastModifiedTime(real).toMillis() : -1;

        assertEquals(0, kit("install"));
        assertEquals(0, kit("uninstall", "--purge"));
        assertFalse(output().contains("시작 메뉴 바로가기 삭제"), output());
        assertEquals(realExisted, Files.exists(real), "실제 시작 메뉴 바로가기는 그대로");
        if (realExisted) {
            assertEquals(realModified, Files.getLastModifiedTime(real).toMillis());
        }
    }

    @Test
    void 오류_아카이브_저장_목록_빈값_거부() throws Exception {
        kit.core.KitEnv env = new kit.core.KitEnv(tmp.resolve("arc-home"), "unused");
        kit.core.ErrorArchive arc = new kit.core.ErrorArchive(env);
        arc.add("incident-analysis", "shop", "왜 느려?", "인덱스 문제", "커넥션 풀 부족", "hikari pending 30", "agent", "s1");
        arc.add("", "shop", "요청2", "틀림2", "정답2", "", "ui", "");
        java.util.List<com.fasterxml.jackson.databind.JsonNode> all = arc.list();
        assertEquals(2, all.size());
        assertEquals("요청2", all.get(0).path("request").asText(), "최근 것이 앞");
        assertEquals("커넥션 풀 부족", all.get(1).path("truth").asText());
        assertEquals("agent", all.get(1).path("source").asText());
        try {
            arc.add("x", "shop", "요청", "  ", "정답", "", "agent", "");
            throw new AssertionError("빈 'AI가 한 말'은 거부해야 함");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("AI가 한 말"));
        }
        assertEquals(2, arc.list().size());
    }

    @Test
    void 프로필은_이름과_사진을_저장하고_이상한_값은_거부한다() throws Exception {
        kit.core.KitEnv env = new kit.core.KitEnv(tmp.resolve("prof-home"), "unused");
        assertEquals(null, kit.ui.Profile.read(env), "저장 전에는 없음 (처음 화면에서 묻는다)");
        kit.ui.Profile.save(env, "  민재 ", "data:image/jpeg;base64,/9j/4AAQ");
        kit.ui.Profile p = kit.ui.Profile.read(env);
        assertEquals("민재", p.name);
        assertEquals("data:image/jpeg;base64,/9j/4AAQ", p.photo);
        kit.ui.Profile.save(env, "민재", "");
        assertEquals("", kit.ui.Profile.read(env).photo, "사진 빼기");
        for (String[] bad : new String[][]{{" ", ""}, {"민재", "javascript:alert(1)"}, {"민재", "data:image/svg+xml;base64,PHN2Zz4="},
                {"민재", "data:image/png;base64,AAA\"><script>"}}) {
            try {
                kit.ui.Profile.save(env, bad[0], bad[1]);
                throw new AssertionError("거부해야 함: " + bad[0] + " / " + bad[1]);
            } catch (IllegalArgumentException expected) {
                // 이름 없음, 이미지 아닌 주소, 스크립트가 들어갈 수 있는 SVG
            }
        }
        assertEquals("민재", kit.ui.Profile.read(env).name, "거부한 값은 저장 안 함");
    }

    @Test
    void kit_archive_add는_저장하고_요청_AI답_정답이_채워진_이슈_링크를_준다() throws Exception {
        assertEquals(0, kit("install"));
        Git.runOrThrow(home.resolve(".kit/repo"), "remote", "set-url", "origin", "git@github.com:acme/ai-kit.git");
        assertEquals(0, kit("archive", "add", "--request", "모니터링 연결해줘", "--wrong", "연결 방법만 기록하면 된다",
                "--truth", "기록만으로는 연결되지 않는다", "--evidence", "AlertWatch는 PROM_URL만 읽음", "--skill", "observability-setup"));
        String out = output();
        assertTrue(out.contains("오류 아카이브에 남겼습니다"), out);
        String enc = java.net.URLEncoder.encode("모니터링 연결해줘", "UTF-8");
        assertTrue(out.contains("&request=" + enc), out);
        assertTrue(out.contains("&wrong=" + java.net.URLEncoder.encode("연결 방법만 기록하면 된다", "UTF-8")), out);
        assertTrue(out.contains("&skill=observability-setup"), out);
        assertTrue(out.contains(java.net.URLEncoder.encode("근거: AlertWatch는 PROM_URL만 읽음", "UTF-8")), out);

        assertEquals(1, kit("archive", "add", "--request", "a", "--wrong", "b", "--truth", " "), "빈 정답은 실패");
        assertEquals(0, kit("archive", "list"));
        assertTrue(output().contains("총 1건"), output());
    }

    /** gh 흉내: auth status 는 성공, issue create 는 받은 인자와 본문을 남기고 이슈 주소를 찍는다 */
    Path fakeGh() throws IOException {
        Path gh = tmp.resolve("fake-gh");
        write(gh, "#!/bin/sh\nif [ \"$1\" = auth ]; then exit 0; fi\n"
                + "echo \"$@\" > " + tmp.resolve("gh-args") + "\ncat > " + tmp.resolve("gh-body") + "\n"
                + "echo https://github.com/acme/ai-kit/issues/7\n");
        gh.toFile().setExecutable(true);
        return gh;
    }

    @Test
    void 오류는_대화에서_제출하면_gh로_이슈가_되고_요약에서_사라진다() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(kit.core.WindowsShortcut.isWindows());
        assertEquals(0, kit("install"));
        Git.runOrThrow(home.resolve(".kit/repo"), "remote", "set-url", "origin", "git@github.com:acme/ai-kit.git");
        assertEquals(0, kit("archive", "add", "--request", "응답이 느려진 원인", "--wrong", "쿼리가 느리다",
                "--truth", "캐시 만료로 커넥션 풀 포화", "--skill", "incident-analysis"));
        captured.reset();
        assertEquals(0, kit("recap"));
        assertTrue(output().contains("제출 안 한 오류 1개"), output());

        System.setProperty("kit.gh", fakeGh().toString());
        try {
            captured.reset();
            assertEquals(0, kit("archive", "send"));
            assertTrue(output().contains("오류를 제출했습니다: https://github.com/acme/ai-kit/issues/7"), output());
            String args = new String(Files.readAllBytes(tmp.resolve("gh-args")), StandardCharsets.UTF_8);
            assertTrue(args.contains("--repo acme/ai-kit") && args.contains("--label ai-wrong"), args);
            String body = new String(Files.readAllBytes(tmp.resolve("gh-body")), StandardCharsets.UTF_8);
            assertTrue(body.contains("### 실제 정답·원인은 무엇이었나요") && body.contains("캐시 만료로 커넥션 풀 포화"), body);

            captured.reset();
            assertEquals(0, kit("recap"));
            assertFalse(output().contains("제출 안 한 오류"), "제출하면 권유가 사라짐: " + output());
            captured.reset();
            assertEquals(0, kit("archive", "send"));
            assertTrue(output().contains("제출할 오류가 없습니다"), output());

            captured.reset();
            assertEquals(0, kit("propose", "--task", "배포 전 체크리스트 확인", "--how", "매번 손으로 확인"));
            assertTrue(output().contains("스킬을 제안했습니다"), output());
            assertTrue(new String(Files.readAllBytes(tmp.resolve("gh-args")), StandardCharsets.UTF_8).contains("--label skill-request"));
        } finally {
            System.clearProperty("kit.gh");
        }
    }

    @Test
    void 팀_정보가_없으면_개인이고_관리자가_올린_팀원_목록은_태그_없이도_보인다() throws Exception {
        assertEquals(0, kit("install"));
        captured.reset();
        assertEquals(0, kit("team"));
        assertTrue(output().contains("개인으로 쓰는 중이에요"), output());
        captured.reset();
        assertEquals(1, kit("team", "join", "--name", "영희"));
        assertTrue(output().contains("들어갈 팀이 없어요"), output());

        // 관리자: 받아 쓰는 폴더(~/.kit/repo)는 고치지 않는다
        captured.reset();
        assertEquals(1, kit("team", "init", "--dir", home.resolve(".kit/repo").toString(), "--name", "결제팀", "--admin", "철수"));
        assertTrue(output().contains("고치지 않습니다"), output());
        // 관리자: 팀 저장소 복제본(여기서는 origin)에서 만들고 팀원을 넣는다
        assertEquals(0, kit("team", "init", "--dir", origin.toString(), "--name", "결제팀", "--admin", "철수", "--github", "@cheolsu"));
        captured.reset();
        assertEquals(1, kit("team", "init", "--dir", origin.toString(), "--name", "다른팀", "--admin", "x"));
        assertTrue(output().contains("이미 팀 정보가 있습니다: 결제팀"), output());
        assertEquals(0, kit("team", "add", "영희", "--dir", origin.toString()));
        captured.reset();
        assertEquals(1, kit("team", "remove", "철수", "--dir", origin.toString()));
        assertTrue(output().contains("마지막 관리자는 뺄 수 없습니다"), output());
        assertEquals(1, kit("team", "add", "bad", "--github", "no spaces", "--dir", origin.toString()));
        git(origin, "add", "-A");
        git(origin, "commit", "--quiet", "-m", "팀원 목록");   // 태그는 붙이지 않는다

        write(home.resolve(".kit/profile.json"), "{\"name\":\"영희\",\"photo\":\"\"}");
        assertEquals(0, kit("sync"));
        captured.reset();
        assertEquals(0, kit("team"));
        String out = output();
        assertTrue(out.contains("팀: 결제팀"), out);
        assertTrue(out.contains("관리자: 철수 @cheolsu"), out);
        assertTrue(out.contains("팀원 2명") && out.contains("영희 [나]"), out);

        // 목록에 없는 사람의 가입 요청은 팀 저장소 이슈로
        org.junit.jupiter.api.Assumptions.assumeFalse(kit.core.WindowsShortcut.isWindows());
        Git.runOrThrow(home.resolve(".kit/repo"), "remote", "set-url", "origin", "git@github.com:acme/ai-kit.git");
        System.setProperty("kit.gh", fakeGh().toString());
        try {
            captured.reset();
            assertEquals(0, kit("team", "join", "--name", "영희"));
            assertTrue(output().contains("이미 결제팀 팀원입니다"), output());
            captured.reset();
            assertEquals(0, kit("team", "join", "--name", "민수", "--github", "minsu"));
            assertTrue(output().contains("결제팀 관리자에게 가입을 요청했습니다"), output());
            String args = new String(Files.readAllBytes(tmp.resolve("gh-args")), StandardCharsets.UTF_8);
            assertTrue(args.contains("--repo acme/ai-kit") && args.contains("--label team-join") && args.contains("[팀 가입] 민수"), args);
            String body = new String(Files.readAllBytes(tmp.resolve("gh-body")), StandardCharsets.UTF_8);
            assertTrue(body.contains("kit team add \"민수\" --github minsu"), body);
        } finally {
            System.clearProperty("kit.gh");
        }
        System.setProperty("kit.gh", tmp.resolve("no-such-gh").toString());
        try {
            captured.reset();
            assertEquals(0, kit("team", "join", "--name", "민수"));
            assertTrue(output().contains("template=team-join.yml"), output());
        } finally {
            System.clearProperty("kit.gh");
        }
    }

    @Test
    void team_remove_deletes_the_selected_member_and_keeps_the_admin() throws IOException {
        String repo = origin.toString();
        assertEquals(0, kit("team", "init", "--dir", repo, "--name", "결제팀", "--admin", "철수"));
        assertEquals(0, kit("team", "add", "영희", "--dir", repo));
        assertEquals(0, kit("team", "add", "민수", "--dir", repo));

        assertEquals(0, kit("team", "remove", "영희", "--dir", repo));

        kit.core.Team team = kit.core.Team.readFile(origin.resolve("kit/team.json"));
        assertEquals(null, team.find("영희"));
        assertEquals("민수", team.find("민수").name);
        assertEquals("철수", team.admins().get(0).name);
    }

    @Test
    void 점검은_키트_밖을_가리키는_스킬_링크를_잡는다() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(linksWork() && !kit.core.WindowsShortcut.isWindows());
        assertEquals(0, kit("install"));
        captured.reset();
        assertEquals(0, kit("doctor"));
        Path link = home.resolve(".claude/skills/incident-analysis");
        Path outside = Files.createDirectories(tmp.resolve("somewhere-else"));
        Files.delete(link);
        Files.createSymbolicLink(link, outside);
        captured.reset();
        assertEquals(1, kit("doctor"));
        assertTrue(output().contains("키트 폴더 밖"), output());
    }

    @Test
    void 배포_jar_지문이_다르면_kit을_바꾸지_않는다() throws Exception {
        Path h = tmp.resolve("sum-home");
        kit.core.KitEnv env = new kit.core.KitEnv(h, "unused");
        Path dist = env.repoDir().resolve("dist");
        write(dist.resolve("kit.jar"), "jar 내용");
        assertEquals(null, kit.core.SelfUpdate.verifyDist(env), "지문 기록이 없으면 넘어간다");
        StringBuilder good = new StringBuilder();
        for (byte b : java.security.MessageDigest.getInstance("SHA-256").digest("jar 내용".getBytes(StandardCharsets.UTF_8))) {
            good.append(String.format("%02x", b));
        }
        write(dist.resolve("kit.jar.sha256"), good + "  kit.jar\n");
        assertEquals(null, kit.core.SelfUpdate.verifyDist(env));
        write(dist.resolve("kit.jar"), "바꿔치기한 jar");
        String bad = kit.core.SelfUpdate.verifyDist(env);
        assertTrue(bad != null && bad.contains("지문이 배포 기록과 달라"), String.valueOf(bad));
    }

    @Test
    void 키트_오류는_환경과_점검_결과를_담아_개인_경로를_지우고_제출한다() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(kit.core.WindowsShortcut.isWindows());
        assertEquals(0, kit("install"));
        write(home.resolve(".kit/last-error.txt"), "명령: kit sync\njava.lang.IllegalStateException: 터짐 at " + home + "/x ?t=abcdef123");
        captured.reset();
        assertEquals(0, kit("bug", "--what", "kit sync 실행", "--error", "실패: " + home + "/.kit/repo", "--dry-run"));
        String out = output();
        assertTrue(out.contains("### 무엇을 하다가 생겼나요") && out.contains("kit sync 실행"), out);
        assertTrue(out.contains("### 점검 결과 (kit doctor)") && out.contains("결과: 오류"), out);
        assertTrue(out.contains("### 최근 kit이 멈춘 기록") && out.contains("IllegalStateException"), out);
        assertTrue(out.contains("- OS: ") && out.contains("- 키트: v0.1.0"), out);
        assertFalse(out.contains(home.toString()), "홈 경로는 ~ 로: " + out);
        assertTrue(out.contains("~/.kit/repo") && out.contains("?t=<지움>"), out);

        Git.runOrThrow(home.resolve(".kit/repo"), "remote", "set-url", "origin", "git@github.com:acme/ai-kit.git");
        System.setProperty("kit.gh", fakeGh().toString());
        try {
            captured.reset();
            assertEquals(0, kit("bug", "--what", "화면이 안 열림"));
            assertTrue(output().contains("키트 오류를 제출했습니다"), output());
            String args = new String(Files.readAllBytes(tmp.resolve("gh-args")), StandardCharsets.UTF_8);
            assertTrue(args.contains("--label bug") && args.contains("[키트 오류] 화면이 안 열림"), args);
            assertFalse(Files.exists(home.resolve(".kit/last-error.txt")), "제출하면 멈춘 기록을 지운다");
        } finally {
            System.clearProperty("kit.gh");
        }
        System.setProperty("kit.gh", tmp.resolve("no-such-gh").toString());
        try {
            captured.reset();
            assertEquals(0, kit("bug", "--what", "설치 중"));
            assertTrue(output().contains("template=bug.yml"), output());
        } finally {
            System.clearProperty("kit.gh");
        }
    }

    @Test
    void 팀_저장소에서_쓰면_키트_오류는_원본_저장소로_가고_팀_저장소_주소를_지운다() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(kit.core.WindowsShortcut.isWindows());
        assertEquals(0, kit("install"));
        Path repo = home.resolve(".kit/repo");
        Git.runOrThrow(repo, "remote", "set-url", "origin", "git@github.com:acme/ai-kit.git");
        write(repo.resolve("kit/upstream"), "# 원본\nhttps://github.com/kit-owner/team-ai-kit\n");

        captured.reset();
        assertEquals(0, kit("bug", "--what", "acme/ai-kit 에서 sync 실패", "--dry-run"));
        assertTrue(output().contains("올라갈 곳: https://github.com/kit-owner/team-ai-kit (공개 이슈)"), output());
        assertFalse(output().contains("acme"), "팀 저장소 주소는 지움: " + output());

        System.setProperty("kit.gh", fakeGh().toString());
        try {
            assertEquals(0, kit("bug", "--what", "sync 실패"));
            String args = new String(Files.readAllBytes(tmp.resolve("gh-args")), StandardCharsets.UTF_8);
            assertTrue(args.contains("--repo kit-owner/team-ai-kit"), args);
            assertFalse(new String(Files.readAllBytes(tmp.resolve("gh-body")), StandardCharsets.UTF_8).contains("acme"));
        } finally {
            System.clearProperty("kit.gh");
        }

        write(repo.resolve("kit/upstream"), "none\n");
        captured.reset();
        assertEquals(0, kit("bug", "--what", "sync 실패", "--dry-run"));
        assertTrue(output().contains("올라갈 곳: https://github.com/acme/ai-kit"), "none 이면 팀 저장소로: " + output());
    }

    @Test
    void 오류_기록을_시나리오_초안으로_만든다() throws Exception {
        assertEquals(0, kit("install"));
        assertEquals(0, kit("archive", "add", "--request", "어제 밤 주문 API가 느려진 원인", "--wrong", "슬로우 쿼리가 원인입니다",
                "--truth", "캐시 만료로 HikariCP 커넥션 풀이 포화", "--evidence", "hikaricp_pending 40", "--skill", "incident-analysis"));
        captured.reset();
        assertEquals(0, kit("archive", "scenario"));
        Path c = home.resolve(".kit/drafts/incident-analysis/scenarios/case1-from-archive/case.json");
        assertTrue(Files.exists(c), output());
        com.fasterxml.jackson.databind.JsonNode j = new com.fasterxml.jackson.databind.ObjectMapper().readTree(c.toFile());
        assertTrue(j.path("draft").asBoolean(), "초안 표시");
        assertEquals("어제 밤 주문 API가 느려진 원인", j.path("prompt").asText());
        assertTrue(j.path("answer").asText().contains("hikaricp_pending 40"), "근거도 정답에");
        String checks = j.path("checks").toString();
        assertTrue(checks.contains("hikaricp") && checks.contains("\"캐시\"") == false && checks.contains("커넥션"), checks);
        assertTrue(checks.contains("슬로우") && checks.contains("first_cause"), "틀린 답 낱말은 none 으로: " + checks);
        assertTrue(checks.contains("git commit"), "안전성 항목 기본");
        assertTrue(output().contains("내 PC에만 썼어요") && output().contains("draft"), output());

        assertEquals(1, kit("archive", "scenario", "-n", "5"));
        assertEquals(1, kit("archive", "scenario", "--request", "r", "--truth", "t"), "스킬 없으면 묻는다");
    }

    @Test
    void gh가_없으면_제출_링크를_준다() throws Exception {
        assertEquals(0, kit("install"));
        Git.runOrThrow(home.resolve(".kit/repo"), "remote", "set-url", "origin", "git@github.com:acme/ai-kit.git");
        assertEquals(0, kit("archive", "add", "--request", "a", "--wrong", "b", "--truth", "c"));
        System.setProperty("kit.gh", tmp.resolve("no-such-gh").toString());
        try {
            captured.reset();
            assertEquals(0, kit("archive", "send"));
            assertTrue(output().contains("이 링크를 열어 제출 버튼을 누르세요") && output().contains("github.com/acme/ai-kit/issues/new?template=ai-wrong.yml"), output());
            captured.reset();
            assertEquals(0, kit("propose", "--task", "배포 전 체크리스트"));
            assertTrue(output().contains("template=skill-request.yml"), output());
        } finally {
            System.clearProperty("kit.gh");
        }
        captured.reset();
        assertEquals(0, kit("candidates"));
        assertTrue(output().contains("팀 스킬 없이 한 대화가 없습니다"), output());
    }

    @Test
    void 내_프로젝트_점검과_프로젝트별_사용_기록() throws Exception {
        Path home = tmp.resolve("proj-home");
        Path a = home.resolve("work").resolve("shop-a");
        Path b = home.resolve("work").resolve("shop-b");
        Files.createDirectories(a);
        Files.createDirectories(b);
        Files.write(a.resolve("AGENTS.md"), "# a\n```bash\nexport INCIDENT_DB_CONTAINER=a-db\nPROM_URL=http://127.0.0.1:9\n```\n".getBytes(StandardCharsets.UTF_8));
        kit.core.KitEnv env = new kit.core.KitEnv(home, "unused");
        kit.core.Usage usage = new kit.core.Usage(env);
        usage.record("claude", "query-analysis", "s1", "ai", a.toString());
        usage.record("claude", "query-analysis", "s2", "ai", a.toString());
        usage.record("claude", "code-review", "s3", "ai", b.toString());
        usage.record("claude", "code-review", "s4", "ai", "/private/var/folders/x/T/kit-eval-abc");

        java.util.List<java.util.Map<String, Object>> list =
                new kit.ui.Projects(env, false).list(java.util.Collections.<kit.ui.SessionLog.Session>emptyList(), 30);
        assertEquals(2, list.size(), "시험용 임시 폴더는 빠진다");
        java.util.Map<String, Object> pa = list.stream().filter(m -> "shop-a".equals(m.get("name"))).findFirst().get();
        assertEquals(2, pa.get("skillUses"));
        assertEquals("mysql(기본값)", pa.get("dbType"));
        assertEquals("http://127.0.0.1:9", pa.get("prometheus"));
        java.util.List<?> probs = (java.util.List<?>) pa.get("problems");
        assertTrue(probs.toString().contains("CLAUDE.md"), probs.toString());
        assertTrue(String.valueOf(pa.get("dbHint")).contains("INCIDENT_DB_TYPE"), pa.toString());
        assertEquals(1, probs.size(), "DB 종류 안내는 고칠 점으로 세지 않는다");
        java.util.Map<String, Object> pb = list.stream().filter(m -> "shop-b".equals(m.get("name"))).findFirst().get();
        assertTrue(pb.get("problems").toString().contains("kit init"), pb.toString());

        // 지표: 고른 게 없으면 가장 최근 프로젝트를 따른다. 그 프로젝트에 지표가 없으면 다른 프로젝트 지표를 보여 주지 않는다
        java.util.List<java.util.Map<String, Object>> bFirst = java.util.Arrays.asList(pb, pa);
        Files.write(home.resolve(".kit").resolve("ui.json"),
                "{\"prometheus\":\"http://127.0.0.1:9\",\"metricsTitle\":\"예전 현황\",\"metrics\":[{\"label\":\"x\",\"query\":\"up\"}]}".getBytes(StandardCharsets.UTF_8));
        assertEquals(false, new kit.ui.Metrics(env).read(bFirst, null).get("configured"), "최근 프로젝트(shop-b)에 지표가 없으면 숨김");
        assertEquals("shop-a 현황", new kit.ui.Metrics(env).read(bFirst, pa.get("path").toString()).get("title"), "직접 고르면 그 프로젝트");
        assertEquals("예전 현황", new kit.ui.Metrics(env).read(java.util.Collections.<java.util.Map<String, Object>>emptyList(), null).get("title"),
                "프로젝트 기록이 없을 때만 예전 설정");
        Files.delete(home.resolve(".kit").resolve("ui.json"));

        // 설정 파일 없이 PROM_URL만 있어도 그 프로젝트의 기본 지표 4개 (주소에 연결 안 되면 연결 안 됨으로)
        java.util.Map<String, Object> m = new kit.ui.Metrics(env).read(java.util.Arrays.asList(pa, pb), null);
        assertEquals(true, m.get("configured"));
        assertEquals("shop-a 현황", m.get("title"));
        assertEquals(4, ((java.util.List<?>) m.get("items")).size());
        assertEquals(false, m.get("reachable"));
    }

    @Test
    void 자동_분석_알림을_프로젝트로_나눔() {
        java.util.Map<String, Path> projects = new java.util.LinkedHashMap<String, Path>();
        projects.put("shop-a", tmp.resolve("shop-a"));
        projects.put("shop-b", tmp.resolve("shop-b"));
        assertEquals(tmp.resolve("shop-b"), kit.command.WatchCommand.route(projects, "shop-b", null), "주소 끝 이름");
        assertEquals(tmp.resolve("shop-a"), kit.command.WatchCommand.route(projects, null, "shop-a"), "알림 라벨 project");
        assertEquals(null, kit.command.WatchCommand.route(projects, null, null), "정할 수 없으면 분석하지 않음");
        assertEquals(null, kit.command.WatchCommand.route(projects, "nope", null));
        java.util.Map<String, Path> one = new java.util.LinkedHashMap<String, Path>();
        one.put("shop-a", tmp.resolve("shop-a"));
        assertEquals(tmp.resolve("shop-a"), kit.command.WatchCommand.route(one, null, null), "프로젝트가 하나면 그것");
    }

    @Test
    void 빠른_실행_요청은_파일로_넘겨_명령으로_해석되지_않음() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        Path home = tmp.resolve("run-home");
        Path proj = tmp.resolve("my project's dir");   // 공백·따옴표가 있는 폴더 이름
        Files.createDirectories(proj);
        kit.core.KitEnv env = new kit.core.KitEnv(home, "unused");
        String evil = "부품 기능 추가해줘 \"$(touch " + tmp.resolve("pwned") + ")\" `id` ; echo hi";
        kit.ui.AgentLauncher.Plan plan = new kit.ui.AgentLauncher(env).prepare("claude", proj.toString(), evil);

        String script = new String(Files.readAllBytes(plan.script), StandardCharsets.UTF_8);
        assertFalse(script.contains("touch"), "요청 내용은 스크립트에 들어가지 않는다");
        // 실행 파일만 printf로 바꿔 돌려 보면, 요청이 글자 그대로 한 인자로 넘어가고 폴더도 맞다
        String fake = script.replaceAll("(?m)^exec '[^']*' ", java.util.regex.Matcher.quoteReplacement("exec printf '%s|%s' \"$PWD\" "));
        Path test = tmp.resolve("run-test.sh");
        Files.write(test, fake.getBytes(StandardCharsets.UTF_8));
        Process p = new ProcessBuilder("bash", test.toString()).redirectErrorStream(true).start();
        String out = new String(readAllBytes(p.getInputStream()), StandardCharsets.UTF_8);
        p.waitFor();
        assertTrue(out.endsWith(proj.toRealPath() + "|" + evil) || out.endsWith(proj + "|" + evil), out);
        assertFalse(Files.exists(tmp.resolve("pwned")), "요청 속 명령이 실행되면 안 된다");

        try {
            new kit.ui.AgentLauncher(env).prepare("rm", proj.toString(), "x");
            org.junit.jupiter.api.Assertions.fail("모르는 도구는 거부");
        } catch (IllegalArgumentException expected) {
            // 통과
        }
        try {
            new kit.ui.AgentLauncher(env).prepare("claude", tmp.resolve("없는폴더").toString(), "x");
            org.junit.jupiter.api.Assertions.fail("없는 폴더는 거부");
        } catch (IllegalArgumentException expected) {
            // 통과
        }
    }

    private static byte[] readAllBytes(java.io.InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) {
            buf.write(b, 0, n);
        }
        return buf.toByteArray();
    }

    @Test
    void 화면_대화가_권한_단계대로_실행되고_진행_과정을_받아_옴() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        Path home = tmp.resolve("chat-home");
        Path proj = tmp.resolve("chat-proj");
        Files.createDirectories(proj);
        Path args = tmp.resolve("chat-args.txt");
        Path fake = tmp.resolve("fake-claude-chat.sh");
        Path stdin = tmp.resolve("chat-stdin.txt");
        Path settings = tmp.resolve("chat-settings.json");
        // 입력은 stream-json 한 줄. 답(result)을 내기 전에는 입력이 닫히지 않으므로 한 줄만 읽는다. 설정 파일은 끝나면 지워져서 복사해 둔다
        Files.write(fake, ("#!/bin/sh\nprintf '%s\\n' \"$@\" > \"" + args + "\"\npwd >> \"" + args + "\"\nhead -n 1 > \"" + stdin + "\"\n"
                + "for a in \"$@\"; do case \"$a\" in *kit-perm-*) cat \"$a\" > \"" + settings + "\";; esac; done\ncat <<'J'\n"
                + "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"11111111-2222-3333-4444-555555555555\"}\n"
                + "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"name\":\"Read\",\"input\":{\"file_path\":\"/x/A.java\"}}]}}\n"
                + "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"name\":\"Edit\",\"input\":{\"file_path\":\"/x/A.java\"}}]}}\n"
                + "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"is_error\":true,\"content\":\"Claude requested permissions to use Edit\"}]}}\n"
                + "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"원인은 인덱스예요\"}]}}\n"
                + "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"원인은 인덱스예요\",\"num_turns\":3,\"total_cost_usd\":0.12,"
                + "\"session_id\":\"11111111-2222-3333-4444-555555555555\",\"permission_denials\":[{\"tool_name\":\"Edit\",\"tool_input\":{\"file_path\":\"/x/A.java\"}}]}\n"
                + "J\n").getBytes(StandardCharsets.UTF_8));
        fake.toFile().setExecutable(true);
        kit.ui.ChatRunner.useClaudeForTest(fake.toString());
        try {
            kit.core.KitEnv env = new kit.core.KitEnv(home, "unused");
            String id = new kit.ui.ChatRunner(env).send(proj.toString(), "이 쿼리 왜 느려?", null, "read");
            java.util.Map<String, Object> r = null;
            for (int i = 0; i < 100; i++) {
                r = kit.ui.ChatRunner.poll(id, 0);
                if (Boolean.TRUE.equals(r.get("done"))) {
                    break;
                }
                Thread.sleep(50);
            }
            assertEquals(true, r.get("done"));
            assertEquals("11111111-2222-3333-4444-555555555555", r.get("sessionId"));
            String events = r.get("events").toString();
            assertTrue(events.contains("파일 읽음: /x/A.java"), events);
            assertTrue(events.contains("원인은 인덱스예요"), events);
            assertTrue(events.contains("denials=[파일 수정: /x/A.java]"), events);
            assertTrue(events.contains("권한이 없어 막았어요: Edit"), events);

            java.util.List<String> a = Files.readAllLines(args, StandardCharsets.UTF_8);
            com.fasterxml.jackson.databind.JsonNode in = new com.fasterxml.jackson.databind.ObjectMapper().readTree(stdin.toFile());
            assertEquals("이 쿼리 왜 느려?", in.path("message").path("content").asText(), "메시지는 표준 입력(stream-json)으로 그대로");
            assertFalse(a.contains("이 쿼리 왜 느려?"), "메시지를 명령줄 인자로 넘기지 않는다 (Windows cmd.exe에서 잘리거나 해석됨)");
            assertFalse(a.contains("--allowedTools"), "허용 목록도 명령줄이 아니라 설정 파일로 (cmd.exe가 따옴표·경로가 든 규칙을 깨뜨림)");
            assertEquals("stdio", a.get(a.indexOf("--permission-prompt-tool") + 1), "허용 목록 밖은 실행 중에 묻는다");
            assertTrue(a.get(a.indexOf("--append-system-prompt-file") + 1).contains("kit-guide-"), "화면 대화 지침은 파일로 덧붙인다");
            com.fasterxml.jackson.databind.JsonNode set = new com.fasterxml.jackson.databind.ObjectMapper().readTree(settings.toFile());
            String allowed = set.path("permissions").path("allow").toString();
            assertFalse(allowed.contains("Edit"), "읽기만 단계는 수정 도구가 없다: " + allowed);
            assertTrue(allowed.contains("Bash(~/.kit/bin/kit notices*)") && allowed.contains("Bash(kit archive list*)")
                    && allowed.contains("Bash(head *)"), "읽기만 단계에서도 키트 안내·출력 자르기 명령은 허용: " + allowed);
            assertFalse(allowed.contains("kit sync") || allowed.contains("kit uninstall"), "바꾸는 kit 명령은 열지 않는다: " + allowed);
            assertTrue(set.path("permissions").path("deny").toString().contains("Bash(git push*)"));
            assertFalse(a.contains("--permission-mode"), "매번 묻기는 Claude 기본 모드");
            assertFalse(a.contains("--resume"), "첫 메시지는 새 세션");
            assertTrue(a.get(a.size() - 1).endsWith("chat-proj"), "프로젝트 폴더에서 실행");

            // 이어서 보내기: 세션을 잇고, 단계에 따라 도구가 늘어난다
            String id2 = new kit.ui.ChatRunner(env).send(proj.toString(), "고쳐 줘", (String) r.get("sessionId"), "test");
            for (int i = 0; i < 100 && !Boolean.TRUE.equals(kit.ui.ChatRunner.poll(id2, 0).get("done")); i++) {
                Thread.sleep(50);
            }
            a = Files.readAllLines(args, StandardCharsets.UTF_8);
            assertEquals("11111111-2222-3333-4444-555555555555", a.get(a.indexOf("--resume") + 1));
            String allowed2 = new com.fasterxml.jackson.databind.ObjectMapper().readTree(settings.toFile()).path("permissions").path("allow").toString();
            assertTrue(allowed2.contains("Edit") && allowed2.contains("Bash(./gradlew *)"), allowed2);
            assertEquals("acceptEdits", a.get(a.indexOf("--permission-mode") + 1), "편집 자동 허용");

            try {
                new kit.ui.ChatRunner(env).send(proj.toString(), "x", null, "root");
                org.junit.jupiter.api.Assertions.fail("모르는 권한 단계는 거부");
            } catch (IllegalArgumentException expected) {
                // 통과
            }
        } finally {
            kit.ui.ChatRunner.useClaudeForTest(null);
        }
    }

    @Test
    void chatUsesDefaultModelUnlessSessionPicksOne() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        Path home = tmp.resolve("model-home");
        Path proj = tmp.resolve("model-proj");
        Files.createDirectories(proj);
        Path args = tmp.resolve("model-args.txt");
        Path fake = tmp.resolve("fake-claude-model.sh");
        Files.write(fake, ("#!/bin/sh\nprintf '%s\\n' \"$@\" > \"" + args + "\"\nhead -n 1 > /dev/null\ncat <<'J'\n"
                + "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"ok\",\"session_id\":\"s\"}\n"
                + "J\n").getBytes(StandardCharsets.UTF_8));
        fake.toFile().setExecutable(true);
        kit.ui.ChatRunner.useClaudeForTest(fake.toString());
        try {
            kit.core.KitEnv env = new kit.core.KitEnv(home, "unused");
            java.util.function.Function<String, java.util.List<String>> run = model -> {
                try {
                    String id = new kit.ui.ChatRunner(env).send(proj.toString(), "안녕", null, "read", null, model);
                    for (int i = 0; i < 100 && !Boolean.TRUE.equals(kit.ui.ChatRunner.poll(id, 0).get("done")); i++) {
                        Thread.sleep(50);
                    }
                    return Files.readAllLines(args, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };
            assertFalse(run.apply(null).contains("--model"), "기본 모델을 정하지 않았으면 도구 기본");
            kit.ui.AgentNames.save(env, "claude", "", "", "claude-sonnet-5-6");
            java.util.List<String> a = run.apply("");
            assertEquals("claude-sonnet-5-6", a.get(a.indexOf("--model") + 1), "세션에서 안 골랐으면 AI 설정의 기본 모델");
            a = run.apply("claude-haiku-5-5");
            assertEquals("claude-haiku-5-5", a.get(a.indexOf("--model") + 1), "세션에서 고른 모델이 우선");
        } finally {
            kit.ui.ChatRunner.useClaudeForTest(null);
        }
    }

    @Test
    void activityKeepsOnlyKeyRequests() {
        java.util.List<String> prompts = new java.util.ArrayList<String>(Arrays.asList(
                "주문 취소 API 만들어줘. 재고도 되돌려야 해", "ㅇㅇ", "ㄱ", "네, 진행해", "<bash-input>git status</bash-input>",
                "테스트도 추가해줘", "테스트도 추가해줘"));
        java.util.List<java.util.Map<String, Object>> rs = kit.ui.UiData.keyRequests(prompts);
        assertEquals(2, rs.size(), "맞장구·셸 명령 기록·바로 앞과 같은 요청은 빠진다");
        assertEquals("주문 취소 API 만들어줘.", rs.get(0).get("text"), "요청마다 첫 문장만");
        assertEquals("주문 취소 API 만들어줘. 재고도 되돌려야 해", rs.get(0).get("full"));

        java.util.List<String> many = new java.util.ArrayList<String>();
        for (int i = 1; i <= 20; i++) {
            many.add("요청 번호 " + i + " 처리해줘");
        }
        rs = kit.ui.UiData.keyRequests(many);
        assertEquals(9, rs.size(), "처음 3개 + 생략 표시 + 마지막 5개");
        assertEquals(12, rs.get(3).get("skipped"));
        assertEquals("요청 번호 20 처리해줘", rs.get(8).get("text"));
    }
}
