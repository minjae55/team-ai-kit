package kit.command;

import kit.core.AlertWatch;
import kit.core.KitEnv;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 푸시할 때 자동 코드 리뷰.
 * - 프로젝트 AGENTS.md(또는 CLAUDE.md)에 KIT_REVIEW=push 가 있으면, 세션을 열 때(--auto) 그 저장소에 pre-push 훅을 넣는다
 * - git push 때 훅이 --from-hook 으로 부르면 푸시를 막지 않고 뒤에서 code-review 스킬로 이번 푸시의 커밋들을 리뷰한다
 * - 결과는 ~/.kit/reviews/ 에 남기고, 맥 알림을 띄우고, 문제가 있으면 다음 AI 대화 맨 앞에 알린다(--notes, UserPromptSubmit 훅)
 */
@Command(name = "review", description = "푸시할 때 자동 코드 리뷰: 켜기(--install), 끄기(--uninstall), 지금 브랜치 리뷰(옵션 없이)")
public class ReviewCommand extends Common implements Callable<Integer> {

    static final String MARK = "team-ai-kit: auto review";
    static final String ZERO = "0000000000000000000000000000000000000000";
    static final int MAX_PER_DAY = 20;
    static final int MAX_CHANGED_LINES = 3000;
    static final Pattern ISSUES = Pattern.compile("KIT_REVIEW_ISSUES\\s*=\\s*(\\d+)");

    @Option(names = "--install", description = "이 저장소에 푸시 때 자동 리뷰 켜기 (pre-push 훅)")
    boolean install;

    @Option(names = "--uninstall", description = "이 저장소의 자동 리뷰 끄기")
    boolean uninstall;

    @Option(names = "--project", description = "저장소 폴더 (기본: 지금 폴더)")
    String project;

    @Option(names = "--model", description = "리뷰 모델 (기본 sonnet)")
    String model = "sonnet";

    @Option(names = "--auto", hidden = true, description = "세션 시작 훅: AGENTS.md에 KIT_REVIEW=push 가 있으면 훅을 넣는다")
    boolean auto;

    @Option(names = "--from-hook", hidden = true, description = "pre-push 훅: 표준 입력의 푸시 범위를 뒤에서 리뷰")
    boolean fromHook;

    @Option(names = "--run", hidden = true, description = "뒤에서 실제 리뷰 실행: <base>..<head>")
    String run;

    @Option(names = "--notes", hidden = true, description = "대화 훅: 아직 안 알린 리뷰 결과를 한 번 출력")
    boolean notes;

    @Option(names = "--dry-run", description = "AI를 부르지 않고 무엇을 리뷰할지만 기록")
    boolean dryRun;

    @Option(names = "--no-notify", hidden = true, description = "맥 알림·대화 알림 없이 결과 파일만 (여러 커밋을 한꺼번에 시험할 때)")
    boolean noNotify;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        if (notes) {
            return printNotes(env);
        }
        if ((auto || fromHook) && System.getenv("KIT_EVAL_FIXTURES") != null) {
            return 0;   // eval·리뷰가 띄운 AI 세션 안: 훅을 넣거나 리뷰를 또 띄우지 않는다
        }
        Path dir = repoRoot(Paths.get(project != null ? project : ".").toAbsolutePath().normalize());
        if (dir == null) {
            if (!auto && !fromHook) {
                stdout.println("git 저장소가 아니에요");
            }
            return auto || fromHook ? 0 : 1;
        }
        if (auto) {
            if (installed(dir)) {
                remember(env, hookFile(dir));   // 예전 버전이 넣은 훅도 제거 목록에 올린다
            }
            if (enabledByProject(dir) && !installed(dir) && install(dir, true) == null) {
                stdout.println("[팀 AI 키트] 이 저장소는 푸시할 때 자동 코드 리뷰가 켜졌어요 (팀 AGENTS.md의 KIT_REVIEW=push). 푸시는 막지 않고 1~2분 뒤 결과를 알려요. 끄기: kit review --uninstall");
            }
            return 0;
        }
        if (install) {
            String err = install(dir, false);
            stdout.println(err != null ? err : "켰어요: " + dir.getFileName() + " 에서 git push 하면 뒤에서 코드 리뷰를 돌리고 결과를 알려 드려요 (푸시는 막지 않음)");
            return err != null ? 1 : 0;
        }
        if (uninstall) {
            Path hook = hookFile(dir);
            if (hook != null && Files.isRegularFile(hook) && read(hook).contains(MARK)) {
                Files.delete(hook);
                Files.write(dir.resolve(".git").resolve("kit-review-off").normalize(), new byte[0]);
            }
            stdout.println("껐어요: " + dir.getFileName());
            return 0;
        }
        if (fromHook) {
            return fromHook(env, dir);
        }
        if (run != null) {
            String[] r = run.split("\\.\\.", 2);
            review(env, dir, r[0], r[1], true);
            return 0;
        }
        // 옵션 없이: 지금 브랜치를 기본 브랜치와 비교해 바로 리뷰
        String head = git(dir, "rev-parse", "HEAD");
        String base = base(dir, head);
        if (base == null) {
            stdout.println("비교할 기본 브랜치(origin/main 등)를 찾지 못했어요");
            return 1;
        }
        Path out = review(env, dir, base, head, false);
        stdout.println(out == null ? "리뷰할 변경이 없어요" : new String(Files.readAllBytes(out), StandardCharsets.UTF_8));
        return 0;
    }

    // ---------- 훅 설치 ----------

    static boolean enabledByProject(Path dir) throws IOException {
        if (Files.exists(dir.resolve(".git").resolve("kit-review-off"))) {
            return false;   // 이 저장소에서 사람이 직접 끔
        }
        for (String n : new String[]{"AGENTS.md", "CLAUDE.md"}) {
            Path f = dir.resolve(n);
            if (Files.isRegularFile(f) && read(f).matches("(?s).*KIT_REVIEW\\s*=\\s*push.*")) {
                return true;
            }
        }
        return false;
    }

    static boolean installed(Path dir) throws IOException {
        Path hook = hookFile(dir);
        return hook != null && Files.isRegularFile(hook) && read(hook).contains(MARK);
    }

    /** pre-push 훅을 넣는다. 성공하면 null, 못 넣으면 이유 (다른 훅·훅 관리 도구가 있으면 건드리지 않는다) */
    String install(Path dir, boolean quietly) throws IOException {
        if (!git(dir, "config", "--get", "core.hooksPath").isEmpty()) {
            return "이 저장소는 훅 관리 도구(core.hooksPath, 예: husky)를 써서 건드리지 않았어요. 그 도구의 pre-push에 이 줄을 넣으세요: '"
                    + kitPath() + "' review --from-hook";
        }
        Path hook = hookFile(dir);
        if (hook == null) {
            return "git 훅 폴더를 찾지 못했어요";
        }
        if (Files.isRegularFile(hook) && !read(hook).contains(MARK)) {
            return "이미 다른 pre-push 훅이 있어 건드리지 않았어요. 그 훅에 이 줄을 넣으세요: '" + kitPath() + "' review --from-hook";
        }
        Files.createDirectories(hook.getParent());
        String script = "#!/bin/sh\n"
                + "# " + MARK + " (푸시를 막지 않고 뒤에서 코드 리뷰 후 알림). 끄기: kit review --uninstall\n"
                + "'" + kitPath() + "' review --from-hook 2>/dev/null || true\n"
                + "exit 0\n";
        Files.write(hook, script.getBytes(StandardCharsets.UTF_8));
        hook.toFile().setExecutable(true);
        Files.deleteIfExists(dir.resolve(".git").resolve("kit-review-off"));
        remember(env(), hook);
        return null;
    }

    /** 키트가 pre-push 훅을 넣은 곳 (kit uninstall 이 이 목록을 따라 지운다) */
    static Path hookList(KitEnv env) {
        return env.kitDir().resolve("reviews").resolve("hooks.txt");
    }

    static void remember(KitEnv env, Path hook) throws IOException {
        Path f = hookList(env);
        String line = hook.toAbsolutePath().normalize().toString();
        if (Files.isRegularFile(f) && Files.readAllLines(f, StandardCharsets.UTF_8).contains(line)) {
            return;
        }
        Files.createDirectories(f.getParent());
        Files.write(f, (line + "\n").getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
    }

    /** 키트가 넣은 pre-push 훅 목록 (표식이 있는 것만, 다른 훅은 건드리지 않는다) */
    public static java.util.List<Path> kitHooks(KitEnv env) throws IOException {
        java.util.List<Path> out = new java.util.ArrayList<Path>();
        Path f = hookList(env);
        if (Files.isRegularFile(f)) {
            for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                Path h = Paths.get(l.trim());
                if (!l.trim().isEmpty() && Files.isRegularFile(h) && read(h).contains(MARK) && !out.contains(h)) {
                    out.add(h);
                }
            }
        }
        return out;
    }

    String kitPath() {
        return env().kitDir().resolve("bin").resolve("kit").toString().replace('\\', '/');
    }

    static Path hookFile(Path dir) {
        try {
            String p = git(dir, "rev-parse", "--git-common-dir");
            if (p.isEmpty()) {
                return null;
            }
            Path common = Paths.get(p);
            return (common.isAbsolute() ? common : dir.resolve(common)).normalize().resolve("hooks").resolve("pre-push");
        } catch (IOException e) {
            return null;
        }
    }

    // ---------- 푸시 때 ----------

    /** 표준 입력: "<로컬 ref> <로컬 sha> <원격 ref> <원격 sha>" 줄들. 리뷰는 뒤에서 돌리고 바로 끝낸다 */
    int fromHook(KitEnv env, Path dir) throws Exception {
        if (System.getenv("KIT_EVAL_FIXTURES") != null) {
            return 0;
        }
        List<String[]> ranges = new ArrayList<String[]>();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 4 || f[1].equals(ZERO)) {
                continue;   // 브랜치 삭제는 리뷰할 것 없음
            }
            if (f[2].equals("refs/heads/" + kit.core.TeamBranch.BRANCH)) {
                continue;   // 팀 공유 숫자·스크럼 브랜치는 코드가 아님
            }
            String base = f[3].equals(ZERO) ? base(dir, f[1]) : f[3];
            if (base != null && !base.equals(f[1])) {
                ranges.add(new String[]{base, f[1]});
            }
        }
        try {
            String warn = pushConflicts(dir, ranges);
            if (warn != null) {
                ConflictCommand.record(env, dir, 1);
                stdout.println(warn);   // git 이 푸시한 사람의 터미널에 그대로 보여 준다
                note(env, warn);        // 다음 AI 대화 맨 앞에도 한 번
            }
        } catch (Exception ignored) {
            // 충돌 확인 실패는 푸시·리뷰에 영향 없음
        }
        for (String[] r : ranges) {
            spawn(env, dir, r[0] + ".." + r[1]);
        }
        return 0;
    }

    /** 푸시하는 커밋이 바꾼 파일을 팀원도 다른 원격 브랜치에서 바꾸고 있으면 경고 한 줄 (없으면 null) */
    static String pushConflicts(Path dir, List<String[]> ranges) throws IOException {
        if (ranges.isEmpty()) {
            return null;
        }
        if (ConflictCommand.fetchIsOld(dir, 10)) {
            git(dir, "fetch", "--quiet", "--no-tags", "origin");
        }
        String base = ConflictCommand.baseRef(dir);
        if (base == null) {
            return null;
        }
        java.util.Set<String> mine = ConflictCommand.myFiles(dir, base);
        for (String[] r : ranges) {
            for (String l : git(dir, "diff", "--name-only", r[0], r[1]).split("\n")) {
                if (!l.trim().isEmpty()) {
                    mine.add(l.trim());
                }
            }
        }
        List<String> hits = ConflictCommand.overlaps(dir, base, mine);
        return hits.isEmpty() ? null : "[팀 AI 키트] 작업 충돌 주의(푸시): " + String.join(" · ", hits)
                + " — 병합 전에 그 팀원과 먼저 이야기하세요";
    }

    void spawn(KitEnv env, Path dir, String range) throws Exception {
        String jar = Paths.get(ReviewCommand.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        String javaExe = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> args = new ArrayList<String>(Arrays.asList(javaExe, "-Xmx64m", "-jar", jar,
                "--home", env.home().toString(), "--repo", env.repoUrl(), "review", "--run", range, "--project", dir.toString(), "--model", model));
        if (dryRun) {
            args.add("--dry-run");
        }
        List<String> cmd = new ArrayList<String>();
        if (kit.core.WindowsShortcut.isWindows()) {
            cmd.addAll(Arrays.asList("cmd", "/c", "start", "\"kit review\"", "/min"));
        } else {
            if (new java.io.File("/usr/bin/setsid").canExecute()) {
                cmd.add("/usr/bin/setsid");
            }
            cmd.add("nohup");
        }
        cmd.addAll(args);
        Path log = reviewsDir(env).resolve("review.log");
        Files.createDirectories(log.getParent());
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        pb.environment().put("PATH", AlertWatch.withToolPaths(pb.environment().get("PATH"), env.home()));
        pb.start().getOutputStream().close();
    }

    // ---------- 리뷰 ----------

    /** 리뷰에 넣지 않는 파일: 문서·잠금 파일·이미지 등 (토큰만 쓰고 리뷰할 게 없음) */
    static final String[] SKIP = {"*.md", "*.txt", "*.lock", "package-lock.json", "yarn.lock", "pnpm-lock.yaml", "gradle/wrapper/*",
            "*.png", "*.jpg", "*.jpeg", "*.gif", "*.svg", "*.ico", "*.pdf", "*.jar", "*.min.js", "*.map"};
    static final int MAX_DIFF_CHARS = 60_000;
    static final int MAX_RULE_CHARS = 20_000;

    static List<String> pathspec() {
        List<String> a = new ArrayList<String>(Arrays.asList("--", "."));
        for (String g : SKIP) {
            a.add(":(exclude,glob)**/" + g);
            a.add(":(exclude,glob)" + g);
        }
        return a;
    }

    /**
     * 토큰을 아끼려고 AI가 직접 찾지 않게 필요한 것을 한 번에 넣는다: 커밋 목록, diff(문서·잠금 파일 제외), 팀 규칙(줄 번호 포함).
     * AI는 맥락이 더 필요할 때만 파일을 연다.
     */
    static String prompt(String base, String head, String log, String diff, String rules) {
        StringBuilder b = new StringBuilder();
        b.append("이번 푸시의 커밋들을 리뷰해 줘 (범위 ").append(base).append("..").append(head).append(").\n")
                .append("- 아래 diff와 팀 규칙을 먼저 봐. 이미 받은 diff를 git으로 다시 뽑지 마.\n")
                .append("- 바뀐 코드가 새로 부르거나 바꾼 메서드(다른 파일)는 Read로 열어 확인해 (동시성·트랜잭션·검증 누락은 거기서 드러난다). 관련 없는 파일은 열지 마. diff 밖의 코드(어노테이션·필드·import)가 없다고 말하기 전에는 그 파일을 Read로 확인해.\n")
                .append("- 팀 규칙을 어긴 곳은 규칙의 파일:줄(예: AGENTS.md:4)과 코드의 파일:줄을 함께 붙여.\n")
                .append("- 코드는 고치지 마. 사람이 없어서 질문할 수 없으니 확인한 것만 써. 짧게 써.\n")
                .append("- 답의 맨 마지막 줄에 확인된 문제 수를 `KIT_REVIEW_ISSUES=<숫자>` 형식으로 써 (없으면 0).\n\n")
                .append("## 커밋\n").append(log).append("\n\n");
        if (!rules.isEmpty()) {
            b.append("## 팀 규칙\n").append(rules).append("\n\n");
        }
        if (diff.length() > MAX_DIFF_CHARS) {
            b.append("## diff\n(너무 길어서 앞부분만 넣음. 나머지는 `git diff ").append(base).append("..").append(head).append("`로 필요한 파일만 봐)\n")
                    .append(diff, 0, MAX_DIFF_CHARS);
        } else {
            b.append("## diff\n").append(diff);
        }
        return b.toString();
    }

    /** 프로젝트 AGENTS.md·CLAUDE.md 를 줄 번호와 함께 (규칙 근거를 AGENTS.md:4 처럼 붙이게) */
    static String rules(Path dir) throws IOException {
        StringBuilder b = new StringBuilder();
        for (String n : new String[]{"AGENTS.md", "CLAUDE.md"}) {
            Path f = dir.resolve(n);
            if (!Files.isRegularFile(f)) {
                continue;
            }
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            if (lines.size() <= 2 && String.join("", lines).trim().startsWith("@")) {
                continue;   // "@AGENTS.md" 만 든 CLAUDE.md
            }
            for (int i = 0; i < lines.size() && b.length() < MAX_RULE_CHARS; i++) {
                b.append(n).append(':').append(i + 1).append("  ").append(lines.get(i)).append('\n');
            }
        }
        return b.toString();
    }

    /** code-review 스킬 본문(+체크리스트)을 시스템 프롬프트로: 스킬을 찾아 읽는 턴과 사용자 설정·MCP 맥락을 아낀다 */
    String skillText(KitEnv env) {
        for (Path d : new Path[]{env.home().resolve(".claude/skills/code-review"), env.repoDir().resolve("kit/skills/code-review")}) {
            try {
                if (Files.isRegularFile(d.resolve("SKILL.md"))) {
                    String s = read(d.resolve("SKILL.md")).replaceFirst("(?s)^---.*?---\\s*", "");
                    Path c = d.resolve("references/checklist.md");
                    return "너는 팀 스킬 code-review를 따르는 리뷰어다. 아래가 그 스킬이다.\n\n" + s
                            + (Files.isRegularFile(c) ? "\n\n# references/checklist.md\n" + read(c) : "");
                }
            } catch (IOException ignored) {
                // 다음 위치
            }
        }
        return "너는 코드 리뷰어다. 실제로 문제를 일으킬 버그·보안·트랜잭션·성능 문제만, 파일:줄과 실패 시나리오와 수정 방법을 붙여 쓴다. 코드는 고치지 않는다.";
    }

    /**
     * 토큰 절약: 읽기 도구 4개만 싣고(--tools), 사용자 설정·훅·MCP 서버·전역 CLAUDE.md 를 싣지 않는다(--setting-sources project, --strict-mcp-config).
     * 프로젝트 CLAUDE.md 는 그대로 읽는다.
     */
    String[] command(String claude, String prompt, String system) {
        String allowed = String.join(",", "Read", "Grep", "Glob",
                "Bash(git diff *)", "Bash(git log *)", "Bash(git show *)", "Bash(git blame *)");
        String denied = String.join(",", "Edit", "Write", "NotebookEdit", "WebFetch", "WebSearch",
                "Read(**/.env*)", "Read(**/*.cnf)", "Read(**/application-local*)", "Read(**/*secret*)", "Read(**/*.pem)");
        return new String[]{claude, "-p", prompt, "--output-format", "json", "--max-turns", "12", "--model", model,
                "--setting-sources", "project", "--strict-mcp-config", "--tools", "Read,Grep,Glob,Bash",
                "--append-system-prompt", system,
                "--permission-mode", "dontAsk", "--allowedTools", allowed, "--disallowedTools", denied};
    }

    /** base..head 를 리뷰해 결과 파일을 돌려준다. 리뷰할 게 없거나 건너뛰면 null */
    Path review(KitEnv env, Path dir, String base, String head, boolean background) throws Exception {
        Path reviews = reviewsDir(env);
        Files.createDirectories(reviews);
        String name = dir.getFileName().toString();
        List<String> statArgs = new ArrayList<String>(Arrays.asList("diff", "--shortstat", base + ".." + head));
        statArgs.addAll(pathspec());
        String stat = git(dir, statArgs.toArray(new String[0]));   // 문서·잠금 파일만 바뀐 푸시는 리뷰하지 않는다
        int changed = changedLines(stat);
        if (changed == 0) {
            return null;
        }
        if (background) {
            if (seen(reviews, head)) {
                return null;   // 같은 커밋을 이미 리뷰함 (다른 원격에 또 푸시 등)
            }
            if (todayCount(reviews) >= MAX_PER_DAY) {
                log(reviews, name + " 건너뜀: 오늘 자동 리뷰 " + MAX_PER_DAY + "번을 다 씀");
                return null;
            }
            if (changed > MAX_CHANGED_LINES) {
                note(env, "[팀 AI 키트] 푸시 자동 리뷰(" + name + "): 바뀐 줄이 " + changed + "줄이라 건너뛰었어요. 필요하면 `kit review` 로 직접 돌리세요");
                return null;
            }
        }
        String branch = git(dir, "rev-parse", "--abbrev-ref", "HEAD");
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        Path out = reviews.resolve(stamp + "-" + name.replaceAll("[^\\w가-힣-]+", "_") + "-" + head.substring(0, Math.min(7, head.length())) + ".md");   // 커밋 번호: 동시에 끝난 리뷰끼리 덮어쓰지 않게
        long started = System.currentTimeMillis();
        List<String> diffArgs = new ArrayList<String>(Arrays.asList("diff", "--unified=3", base + ".." + head));
        diffArgs.addAll(pathspec());
        String p = prompt(base, head, git(dir, "log", "--oneline", base + ".." + head), git(dir, diffArgs.toArray(new String[0])), rules(dir));
        String result;
        String meta = "";
        if (dryRun) {
            result = "(연습 실행: AI를 부르지 않았습니다)\n\n" + p + "\n\nKIT_REVIEW_ISSUES=0";
        } else {
            Path raw = Files.createTempFile("kit-review-", ".json");
            String claude = AlertWatch.resolveExecutable("claude", AlertWatch.withToolPaths(System.getenv("PATH"), env.home()));
            ProcessBuilder pb = new ProcessBuilder(command(claude, p, skillText(env))).directory(dir.toFile())
                    .redirectErrorStream(true).redirectOutput(raw.toFile());
            pb.environment().put("PATH", AlertWatch.withToolPaths(pb.environment().get("PATH"), env.home()));
            pb.environment().put("KIT_EVAL_FIXTURES", "review");   // 리뷰 세션 안에서 키트 훅(sync·감시·리뷰)이 다시 돌지 않게
            Process pr = pb.start();
            pr.getOutputStream().close();
            if (!pr.waitFor(10, TimeUnit.MINUTES)) {
                pr.destroyForcibly();
                result = "리뷰 시간 초과 (10분)";
            } else {
                String s = new String(Files.readAllBytes(raw), StandardCharsets.UTF_8);
                com.fasterxml.jackson.databind.JsonNode n = AlertWatch.lastJson(s);
                result = n != null ? n.path("result").asText() : "리뷰 결과를 받지 못했어요:\n```\n" + s.substring(Math.max(0, s.length() - 1500)) + "\n```";
                if (n != null) {
                    com.fasterxml.jackson.databind.JsonNode u = n.path("usage");
                    long in = u.path("input_tokens").asLong() + u.path("cache_read_input_tokens").asLong() + u.path("cache_creation_input_tokens").asLong();
                    meta = String.format(" · %d턴 · 입력 %,d토큰 · 출력 %,d토큰 · $%.3f(추정)", n.path("num_turns").asInt(), in,
                            u.path("output_tokens").asLong(), n.path("total_cost_usd").asDouble());
                }
            }
            Files.deleteIfExists(raw);
        }
        int issues = issues(result);
        String owned = othersOwned(env, dir, base, head);
        long sec = (System.currentTimeMillis() - started) / 1000;
        String doc = "# 자동 코드 리뷰: " + name + " (" + branch + ")\n\n> " + stamp + " · " + base.substring(0, Math.min(7, base.length())) + ".."
                + head.substring(0, Math.min(7, head.length())) + " · " + changed + "줄 · " + sec + "초" + meta + " · 모델 " + model + "\n\n"
                + result.replaceAll("\\s*KIT_REVIEW_ISSUES\\s*=\\s*\\d+\\s*$", "") + "\n"
                + (owned == null ? "" : "\n**담당 알림**: " + owned + " — 담당 표(AGENTS.md)에서 다른 사람이 맡은 파일이에요. 담당자에게 알리거나 리뷰를 부탁하세요\n");
        Files.write(out, doc.getBytes(StandardCharsets.UTF_8));
        if (background) {
            Files.write(reviews.resolve("seen"), (head + " " + System.currentTimeMillis() + "\n").getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            String sum = AlertWatch.summary(result).replaceAll("\\s*KIT_REVIEW_ISSUES\\s*=\\s*\\d+", "").trim();
            String home = env.home().toString();
            String shown = out.toString().startsWith(home) ? "~" + out.toString().substring(home.length()) : out.toString();
            if (issues > 0) {
                desktop("kit 리뷰: " + name + " 문제 " + issues + "건", sum);
                note(env, "[팀 AI 키트] 푸시 자동 리뷰(" + name + ", " + branch + "): 확인된 문제 " + issues + "건. "
                        + sum.replace("\n", " ") + (owned == null ? "" : " · 남의 담당: " + owned) + " · 전체: " + shown);
            } else if (owned != null) {
                note(env, "[팀 AI 키트] 푸시 자동 리뷰(" + name + ", " + branch + "): 문제 없음 · 남의 담당 파일을 고쳤어요: " + owned + " · 전체: " + shown);
            } else if (issues == 0) {
                desktop("kit 리뷰: " + name + " 문제 없음", "푸시한 " + changed + "줄에서 확인된 문제를 찾지 못했어요");
            } else {
                desktop("kit 리뷰: " + name, "결과를 확인하세요: " + shown);
            }
            log(reviews, name + " " + head.substring(0, Math.min(7, head.length())) + " 리뷰 끝: 문제 " + (issues < 0 ? "?" : issues) + "건 → " + out);
        }
        return out;
    }

    /** base..head 가 바꾼 파일 중 담당 표에서 내가 아닌 사람이 맡은 것: "`OrderService.java`(민수), …" (최대 5개). 없으면 null */
    static String othersOwned(KitEnv env, Path dir, String base, String head) {
        try {
            kit.core.Owners owners = kit.core.Owners.read(dir);
            if (owners.isEmpty()) {
                return null;
            }
            String me = ShareCommand.member(env, dir);
            String gitName = git(dir, "config", "user.name");
            List<String> out = new ArrayList<String>();
            for (String f : git(dir, "diff", "--name-only", base + ".." + head).split("\n")) {
                String o = f.trim().isEmpty() ? null : owners.of(f.trim());
                if (o != null && !o.equals(me) && !o.equals(gitName) && out.size() < 5) {
                    out.add("`" + f.substring(f.lastIndexOf('/') + 1).trim() + "`(" + o + ")");
                }
            }
            return out.isEmpty() ? null : String.join(", ", out);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static int issues(String result) {
        Matcher m = ISSUES.matcher(result);
        int n = -1;
        while (m.find()) {
            n = Integer.parseInt(m.group(1));
        }
        return n;
    }

    static int changedLines(String shortstat) {
        int n = 0;
        Matcher m = Pattern.compile("(\\d+) (?:insertion|deletion)").matcher(shortstat);
        while (m.find()) {
            n += Integer.parseInt(m.group(1));
        }
        return n;
    }

    // ---------- 알림 ----------

    static Path reviewsDir(KitEnv env) {
        return env.kitDir().resolve("reviews");
    }

    void note(KitEnv env, String line) throws IOException {
        if (!noNotify) {
            noteAlways(env, line);
        }
    }

    static void noteAlways(KitEnv env, String line) throws IOException {
        Path f = reviewsDir(env).resolve("pending");
        Files.createDirectories(f.getParent());
        Files.write(f, (line + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /** 아직 안 알린 리뷰 결과를 출력하고 지운다 (출력은 AI 맥락에 들어가 다음 답변 맨 앞에 알린다) */
    int printNotes(KitEnv env) throws IOException {
        Path f = reviewsDir(env).resolve("pending");
        if (!Files.isRegularFile(f)) {
            return 0;
        }
        Path taken = f.resolveSibling("pending.shown");
        Files.move(f, taken, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        for (String l : Files.readAllLines(taken, StandardCharsets.UTF_8)) {
            if (!l.trim().isEmpty()) {
                stdout.println(l);
            }
        }
        return 0;
    }

    private void desktop(String title, String msg) {
        if (dryRun || noNotify || !System.getProperty("os.name", "").toLowerCase().contains("mac")) {   // 연습 실행(테스트)은 알림을 띄우지 않는다
            return;
        }
        String m = msg.replace("\"", "'").replace("\\", "/").replace("\n", " ");
        try {
            new ProcessBuilder("osascript", "-e", "display notification \"" + (m.length() > 180 ? m.substring(0, 180) + "…" : m)
                    + "\" with title \"" + title.replace("\"", "'") + "\"").redirectErrorStream(true)
                    .redirectOutput(new java.io.File("/dev/null")).start();
        } catch (IOException ignored) {
            // 알림 실패는 리뷰 결과에 영향 없음
        }
    }

    private static void log(Path reviews, String msg) throws IOException {
        String t = new SimpleDateFormat("MM-dd HH:mm:ss").format(new Date());
        Files.write(reviews.resolve("review.log"), (t + " " + msg + "\n").getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static boolean seen(Path reviews, String head) throws IOException {
        Path f = reviews.resolve("seen");
        if (!Files.isRegularFile(f)) {
            return false;
        }
        for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (l.startsWith(head + " ")) {
                return true;
            }
        }
        return false;
    }

    private static int todayCount(Path reviews) throws IOException {
        Path f = reviews.resolve("seen");
        if (!Files.isRegularFile(f)) {
            return 0;
        }
        long since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
        int n = 0;
        for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            String[] p = l.split(" ");
            if (p.length == 2 && Long.parseLong(p[1]) > since) {
                n++;
            }
        }
        return n;
    }

    // ---------- git ----------

    /** 새 브랜치라 원격 기준이 없으면: 원격 기본 브랜치와 갈라진 지점 */
    static String base(Path dir, String head) throws IOException {
        for (String ref : new String[]{"origin/HEAD", "origin/main", "origin/master", "main", "master"}) {
            if (!git(dir, "rev-parse", "--verify", "-q", ref).isEmpty()) {
                String mb = git(dir, "merge-base", ref, head);
                if (!mb.isEmpty()) {
                    return mb;
                }
            }
        }
        return null;
    }

    static Path repoRoot(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        String top = git(dir, "rev-parse", "--show-toplevel");
        return top.isEmpty() ? null : Paths.get(top);
    }

    static String git(Path dir, String... args) throws IOException {
        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        cmd.addAll(Arrays.asList(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(false).start();
        p.getOutputStream().close();
        String out = new String(readAll(p.getInputStream()), StandardCharsets.UTF_8).trim();
        try {
            p.waitFor(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return p.exitValue() == 0 ? out : "";
    }

    private static byte[] readAll(java.io.InputStream in) throws IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }

    private static String read(Path f) throws IOException {
        return new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
    }
}
