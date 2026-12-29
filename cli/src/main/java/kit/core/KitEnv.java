package kit.core;

import java.nio.file.Path;
import java.nio.file.Paths;

/** 키트가 쓰는 경로 모음. 테스트에서는 home을 임시 폴더로 바꿔 실제 홈을 건드리지 않는다. */
public final class KitEnv {

    public static final String DEFAULT_REPO = "https://github.com/minjae55/team-ai-kit.git";

    private final Path home;
    private final String repoUrl;

    public KitEnv(Path home, String repoUrl) {
        this.home = home.toAbsolutePath().normalize();
        this.repoUrl = repoUrl;
    }

    /** --home, KIT_HOME_DIR 환경 변수, user.home 순서로 홈 폴더를 정한다. */
    public static KitEnv resolve(String homeOption, String repoOption) {
        String home = firstNonBlank(homeOption, System.getenv("KIT_HOME_DIR"), System.getProperty("user.home"));
        String repo = firstNonBlank(repoOption, System.getenv("KIT_REPO"), DEFAULT_REPO);
        return new KitEnv(Paths.get(home), repo);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }

    public Path home() { return home; }
    public String repoUrl() { return repoUrl; }
    public Path kitDir() { return home.resolve(".kit"); }
    public Path repoDir() { return kitDir().resolve("repo"); }
    public Path lockFile() { return kitDir().resolve("kit.lock.json"); }
    public Path skillsSource() { return repoDir().resolve("kit").resolve("skills"); }
    public Path contextSource() { return repoDir().resolve("kit").resolve("context").resolve("AGENTS.md"); }
    /** 지침 모드를 적어 둔 파일 (kit mode). 없으면 가벼운 모드 */
    public Path contextModeFile() { return kitDir().resolve("context-mode"); }
    /** light(기본) 또는 full */
    public String contextMode() {
        try {
            Path f = contextModeFile();
            if (java.nio.file.Files.isRegularFile(f)
                    && "full".equals(new String(java.nio.file.Files.readAllBytes(f), java.nio.charset.StandardCharsets.UTF_8).trim())) {
                return "full";
            }
        } catch (java.io.IOException e) {
            // 읽지 못하면 기본값
        }
        return "light";
    }
    /** 모드별 부가 지침 (AGENTS-light.md / AGENTS-full.md). 모드 파일이 없는 옛 버전 키트면 null */
    public Path contextModeSource() {
        Path f = contextSource().resolveSibling("AGENTS-" + contextMode() + ".md");
        return java.nio.file.Files.isRegularFile(f) ? f : null;
    }

    /** 두 번째 출처: 팀 스킬·팀 원칙만 담은 팀 저장소 (kit team source). 키트 프로그램·공용 스킬은 repoDir에서 받는다 */
    public Path teamRepoDir() { return kitDir().resolve("team-repo"); }
    /** 팀 저장소의 스킬 폴더. 팀 전용 저장소는 skills/, 키트를 복제한 저장소는 kit/skills/ */
    public Path teamSkillsSource() {
        Path own = teamRepoDir().resolve("skills");
        return java.nio.file.Files.isDirectory(own) ? own : teamRepoDir().resolve("kit").resolve("skills");
    }
    public Path teamContextSource() {
        Path own = teamRepoDir().resolve("context").resolve("AGENTS.md");
        return java.nio.file.Files.isRegularFile(own) ? own : teamRepoDir().resolve("kit").resolve("context").resolve("AGENTS.md");
    }
    /** 팀 저장소에 원칙 파일이 있고, 공용 원칙과 다른 파일일 때만 (키트를 복제한 저장소는 같은 내용일 수 있음) */
    public boolean hasTeamContext() {
        Path t = teamContextSource();
        if (!java.nio.file.Files.isRegularFile(t)) {
            return false;
        }
        try {
            return !java.util.Arrays.equals(java.nio.file.Files.readAllBytes(t), java.nio.file.Files.readAllBytes(contextSource()));
        } catch (java.io.IOException e) {
            return true;
        }
    }
    /** 스킬 원본 폴더. 같은 이름이면 팀 저장소의 스킬이 공용 스킬을 대신한다 */
    public Path skillSource(String name) {
        Path team = teamSkillsSource().resolve(name);
        return java.nio.file.Files.isRegularFile(team.resolve("SKILL.md")) ? team : skillsSource().resolve(name);
    }

    /** 홈 아래 경로면 ~/... 로, 아니면 절대 경로로 표시한다 (지침 파일 import 줄에 사용). */
    public String display(Path p) {
        Path abs = p.toAbsolutePath().normalize();
        Path realHome = Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize();
        if (home.equals(realHome) && abs.startsWith(home)) {
            return "~/" + home.relativize(abs).toString().replace('\\', '/');
        }
        return abs.toString();
    }
}
