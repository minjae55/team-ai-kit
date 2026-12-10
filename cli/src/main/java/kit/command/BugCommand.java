package kit.command;

import kit.core.Git;
import kit.core.IssueSender;
import kit.core.KitEnv;
import kit.core.LockFile;
import kit.core.Upstream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/**
 * 키트 자체 오류(설치 실패, 명령 오류, 화면 문제)를 키트 원본 저장소(kit/upstream, 없으면 설치한 저장소) 이슈로 제출한다 (양식: bug).
 * 원본으로 보낼 때는 회사·팀 저장소 주소도 지운다.
 * 버전·OS·Java·AI 도구와 점검(doctor) 결과, 최근 멈춘 오류(~/.kit/last-error.txt)를 담고, 홈 경로·사용자 이름·토큰은 지운다.
 * 대화에서 AI가 내용을 보여 주고 사람이 "응"이라고 한 뒤에만 실행한다. --dry-run 은 올릴 내용만 보여 준다.
 */
@Command(name = "bug", description = "키트 오류를 키트 저장소 이슈로 제출한다 (버전·OS·점검 결과를 담고 개인 경로는 지움). gh 로그인돼 있으면 바로, 아니면 링크")
public class BugCommand extends Common implements Callable<Integer> {

    static final long RECENT_MS = 24L * 60 * 60 * 1000;
    static final int MAX_LINK = 6000;   // 브라우저·GitHub 주소 길이 한계 안쪽

    @Option(names = "--what", required = true, description = "무엇을 하다가 생겼나요 (예: kit sync 실행, 설치 중)")
    String what;

    @Option(names = "--error", description = "오류 메시지나 이상했던 점")
    String error;

    @Option(names = "--dry-run", description = "올릴 내용만 보여 주고 올리지 않는다")
    boolean dryRun;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        String web = Upstream.web(env);
        boolean toUpstream = Upstream.configured(env) != null;
        String body = body(env);
        String summary = redact(what.trim(), env);
        if (toUpstream) {
            body = hideTeamRepo(body, env);
            summary = hideTeamRepo(summary, env);
        }
        String title = "[키트 오류] " + (summary.length() > 50 ? summary.substring(0, 50) + "…" : summary);
        if (dryRun) {
            stdout.println("올라갈 곳: " + (web == null ? "(GitHub 저장소가 아님)" : web + " (공개 이슈)"));
            stdout.println("제목: " + title);
            stdout.println(body);
            stdout.println("(미리보기. 올리려면 --dry-run 없이 다시 실행)");
            return 0;
        }
        String shortBody = body.length() > MAX_LINK ? body.substring(0, MAX_LINK) + "\n…(길어서 잘림)" : body;
        String link = web == null ? null : web + "/issues/new?template=bug.yml"
                + "&title=" + URLEncoder.encode(title, "UTF-8")
                + "&body=" + URLEncoder.encode(shortBody, "UTF-8");
        IssueSender.Result r = web == null ? IssueSender.send(env, title, body, "bug", null)
                : IssueSender.send(Upstream.slug(web), title, body, "bug", link);
        if (r.created) {
            stdout.println("키트 오류를 제출했습니다: " + r.url);
            Files.deleteIfExists(env.kitDir().resolve("last-error.txt"));
            return 0;
        }
        if (r.url != null) {
            if (!r.message.isEmpty()) {
                stdout.println(r.message);
            }
            stdout.println("gh 로그인이 안 돼 있어 바로 올리지 못했습니다. 이 링크를 열어 내용을 확인하고 제출 버튼을 누르세요:");
            stdout.println("  " + r.url);
            return 0;
        }
        stdout.println(r.message);
        stdout.println("아래 내용을 키트 관리자에게 직접 보내 주세요:\n" + body);
        return 1;
    }

    String body(KitEnv env) {
        StringBuilder b = new StringBuilder();
        b.append("### 무엇을 하다가 생겼나요\n\n").append(what.trim()).append("\n\n");
        b.append("### 오류 메시지\n\n").append(block(error == null || error.trim().isEmpty() ? "(적지 않음)" : error.trim())).append("\n");
        b.append("### 환경\n\n");
        String ver = null;
        try {
            LockFile lock = LockFile.readOrNull(env.lockFile());
            ver = lock == null ? null : lock.version;
            if (lock != null) {
                b.append("- 키트: ").append(lock.version).append(" (").append(lock.commit).append(")\n");
                b.append("- AI 도구: ").append(lock.tools.isEmpty() ? "없음" : String.join(", ", lock.tools.keySet())).append("\n");
            }
        } catch (Exception ignored) {
            // 설치 기록이 깨졌으면 아래 점검 결과에 드러난다
        }
        if (ver == null) {
            b.append("- 키트: 설치 기록 없음\n");
        }
        String jar = BugCommand.class.getPackage().getImplementationVersion();
        b.append("- kit 실행 파일: ").append(jar == null ? "개발 빌드" : "v" + jar).append("\n");
        b.append("- OS: ").append(System.getProperty("os.name")).append(" ").append(System.getProperty("os.version"))
                .append(" (").append(System.getProperty("os.arch")).append(")\n");
        b.append("- Java: ").append(System.getProperty("java.version")).append("\n\n");
        Path last = env.kitDir().resolve("last-error.txt");
        try {
            if (Files.isRegularFile(last) && System.currentTimeMillis() - Files.getLastModifiedTime(last).toMillis() < RECENT_MS) {
                String t = new String(Files.readAllBytes(last), StandardCharsets.UTF_8);
                b.append("### 최근 kit이 멈춘 기록\n\n").append(block(t.length() > 3000 ? t.substring(0, 3000) + "\n…" : t)).append("\n");
            }
        } catch (Exception ignored) {
            // 없으면 뺀다
        }
        b.append("### 점검 결과 (kit doctor)\n\n").append(block(doctor())).append("\n");
        b.append("_kit bug 로 제출. 홈 경로·사용자 이름·토큰은 지웠어요_\n");
        return redact(b.toString(), env);
    }

    /** 같은 프로세스에서 kit doctor 를 돌려 출력을 받는다 */
    private String doctor() {
        PrintStream real = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(buf, true, "UTF-8"));
            kit.KitCommand r = root();
            java.util.List<String> args = new java.util.ArrayList<String>();
            if (r.home != null) {
                args.add("--home");
                args.add(r.home);
            }
            if (r.repo != null) {
                args.add("--repo");
                args.add(r.repo);
            }
            args.add("doctor");
            kit.Main.run(args.toArray(new String[0]));
        } catch (Exception e) {
            return "점검 실패: " + e;
        } finally {
            System.setOut(real);
        }
        String out = new String(buf.toByteArray(), StandardCharsets.UTF_8).trim();
        return out.length() > 4000 ? out.substring(0, 4000) + "\n…" : out;
    }

    /** 원본에 올릴 때: 회사·팀 저장소 주소(origin, 웹 주소, owner/name)를 지운다 */
    static String hideTeamRepo(String s, KitEnv env) {
        String origin = Git.originUrl(env.repoDir());
        String out = s;
        if (origin != null && !origin.trim().isEmpty()) {
            out = out.replace(origin.trim(), "<팀 저장소>");
        }
        String web = Git.githubWebUrl(origin);
        if (web != null) {
            out = out.replace(web, "<팀 저장소>").replace(Upstream.slug(web), "<팀 저장소>");
        }
        return out;
    }

    static String block(String s) {
        return "```\n" + s.replace("```", "'''") + "\n```\n";
    }

    /** 홈 경로 → ~, 사용자 이름 → <사용자>, 화면 열쇠(?t=…)·토큰 모양 → 지움 */
    static String redact(String s, KitEnv env) {
        String home = env.home().toAbsolutePath().toString();
        String out = s.replace(home, "~").replace(home.replace('\\', '/'), "~");
        String user = System.getProperty("user.name", "");
        if (user.length() >= 3) {
            out = out.replaceAll("(?i)(?<![A-Za-z0-9])" + java.util.regex.Pattern.quote(user) + "(?![A-Za-z0-9])", "<사용자>");
        }
        out = out.replaceAll("([?&]t=)[A-Za-z0-9]+", "$1<지움>");
        out = out.replaceAll("\\b(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9_-]{20,}|xox[abprs]-[A-Za-z0-9-]{10,})", "<토큰 지움>");
        return out;
    }
}
