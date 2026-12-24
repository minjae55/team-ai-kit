package kit.command;

import kit.core.ProjectScan;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.Callable;

@Command(name = "init", description = "프로젝트 폴더를 훑어 AI 작업 지침(AGENTS.md) 초안을 만든다. 기존 AGENTS.md는 덮어쓰지 않는다")
public class InitCommand extends Common implements Callable<Integer> {

    @Option(names = "--dir", description = "프로젝트 폴더 (기본: 현재 폴더)")
    String dir = ".";

    @Option(names = "--print", description = "파일을 만들지 않고 초안만 보여 준다")
    boolean print;

    @Option(names = "--team", description = "팀 프로젝트 시작용: 푸시 자동 리뷰(KIT_REVIEW=push), 담당 표, 실행, 팀 규칙, 커밋 규칙까지 넣는다")
    boolean team;

    @Option(names = "--ci", description = "PR 자동 리뷰 GitHub Actions 워크플로(.github/workflows/kit-pr-review.yml)를 만든다. --team 없이 쓰면 워크플로만 만든다")
    boolean ci;

    static final String WORKFLOW = ".github/workflows/kit-pr-review.yml";

    @Override
    public Integer call() throws Exception {
        Path root = Paths.get(dir).toAbsolutePath().normalize();
        if (ci) {
            int code = workflow(root);
            if (!team || code != 0) {
                return code;
            }
        }
        ProjectScan s = ProjectScan.scan(root);
        String draft = team ? s.teamDraft(root) : s.draft();
        if (print) {
            stdout.print(draft);
            return 0;
        }
        Path agents = root.resolve("AGENTS.md");
        Path target = Files.exists(agents) ? root.resolve("AGENTS.kit-draft.md") : agents;
        Files.write(target, draft.getBytes(StandardCharsets.UTF_8));
        stdout.println((target.equals(agents) ? "만들었습니다: " : "AGENTS.md가 이미 있어서 따로 만들었습니다 (비교해서 필요한 부분만 옮기세요): ") + target);
        stdout.println("  찾은 것: " + (s.framework.isEmpty() ? "앱 종류 모름" : s.framework)
                + ", 서비스 " + s.services.size() + "개" + (s.composeFiles.isEmpty() ? "" : " (" + String.join(", ", s.composeFiles) + ")")
                + (s.hasK6 ? ", k6" : "") + (s.hasLogs ? ", logs" : ""));
        Path claude = root.resolve("CLAUDE.md");
        if (!Files.exists(claude)) {
            Files.write(claude, "@AGENTS.md\n".getBytes(StandardCharsets.UTF_8));
            stdout.println("만들었습니다: " + claude + " (@AGENTS.md: Claude Code가 AGENTS.md를 읽게 함)");
        } else if (!new String(Files.readAllBytes(claude), StandardCharsets.UTF_8).contains("@AGENTS.md")) {
            stdout.println("참고: CLAUDE.md에 @AGENTS.md 줄이 없습니다. Claude Code가 AGENTS.md를 읽게 하려면 맨 위에 추가하세요");
        }
        if (team) {
            stdout.println("팀 시작: 첫 회의에서 담당 표의 (이름)과 팀 규칙을 정해 채운 뒤 PR로 올리세요. 병합되면 팀원 모두의 AI가 이 규칙을 따르고, 푸시 자동 리뷰가 이 규칙을 근거로 지적해요");
        }
        stdout.println("다음: 초안의 \"(확인 필요)\"를 채우세요. DB 접속 정보 파일 경로는 직접 적고, AI에게 그 파일을 열게 하지 마세요");
        return 0;
    }

    /** PR 자동 리뷰 워크플로. 이미 있으면 덮어쓰지 않는다 */
    int workflow(Path root) throws Exception {
        Path f = root.resolve(WORKFLOW);
        if (Files.exists(f)) {
            stdout.println("이미 있어서 그대로 뒀어요: " + f);
            return 0;
        }
        String text;
        try (java.io.InputStream in = InitCommand.class.getResourceAsStream("/templates/kit-pr-review.yml")) {
            if (in == null) {
                stdout.println("워크플로 틀을 찾지 못했어요 (kit 설치가 깨졌을 수 있어요: kit doctor)");
                return 1;
            }
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
            }
            text = new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
        text = text.replace("__KIT_REPO__", kitRepoUrl());
        Files.createDirectories(f.getParent());
        Files.write(f, text.getBytes(StandardCharsets.UTF_8));
        stdout.println("만들었습니다: " + f);
        stdout.println("  PR이 열리면 GitHub에서 팀 규칙(AGENTS.md)과 code-review 스킬로 리뷰해 PR에 코멘트를 달아요");
        stdout.println("  남은 일: 1) 터미널에서 claude setup-token 으로 토큰 만들기 2) 저장소 Settings → Secrets and variables → Actions 에 CLAUDE_CODE_OAUTH_TOKEN 으로 넣기 3) 이 파일을 커밋해 기본 브랜치에 올리기");
        stdout.println("  사용량: 토큰을 만든 사람의 Claude 구독으로 모든 팀원 PR이 리뷰돼요. 초안 PR·문서만 바뀐 PR은 건너뛰고, 리뷰 한 번에 최대 12턴");
        return 0;
    }

    /** 워크플로가 스킬을 받아 올 팀 키트 저장소: 이 PC 키트의 origin 주소 (https 로), 없으면 원본 키트 */
    String kitRepoUrl() {
        String url = null;
        try {
            url = kit.core.Git.originUrl(env().repoDir());
        } catch (RuntimeException ignored) {
            // 아래 기본값
        }
        if (url == null || url.trim().isEmpty() || !(url.startsWith("https://") || url.startsWith("git@github.com:"))) {
            return "https://github.com/minjae55/team-ai-kit";
        }
        url = url.trim().replaceFirst("^https://[^@/]+@", "https://");   // 주소 속 계정·토큰은 파일에 옮기지 않는다
        return url.startsWith("git@github.com:") ? "https://github.com/" + url.substring("git@github.com:".length()) : url;
    }
}
