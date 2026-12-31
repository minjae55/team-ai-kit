package kit.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 두 출처 구조: 키트 프로그램·공용 스킬·공용 원칙은 키트 저장소(~/.kit/repo)에서,
 * 팀 스킬·팀 원칙은 팀 저장소(~/.kit/team-repo)에서 받는다.
 * 팀 저장소 모양: skills/&lt;이름&gt;/SKILL.md, context/AGENTS.md (둘 다 선택). 키트를 복제한 저장소(kit/skills)도 읽는다.
 */
public final class TeamSource {

    private TeamSource() { }

    /** 공용 원칙 뒤에 모드 지침과 팀 원칙을 붙인 지침 본문 (Codex·Gemini처럼 파일을 불러오지 못하는 도구용) */
    public static String contextText(KitEnv env) throws IOException {
        String core = ManagedBlock.read(env.contextSource()).trim();
        if (env.contextModeSource() != null) {
            core += "\n\n" + ManagedBlock.read(env.contextModeSource()).trim();
        }
        for (java.nio.file.Path t : env.teamContextSources()) {   // 연결한 팀마다 팀 원칙을 차례로
            core += "\n\n" + ManagedBlock.read(t).trim();
        }
        return core;
    }

    /** 팀 저장소가 바뀐 내용 (sync 출력용). 스킬 폴더별로 새로 생김·바뀜·빠짐을 한 줄씩 */
    public static List<String> changes(KitEnv env, String before, String after, List<String> beforeSkills, List<String> afterSkills) {
        List<String> lines = new ArrayList<String>();
        if (after == null || after.equals(before)) {
            return lines;
        }
        if (before == null) {
            lines.add("팀 저장소 연결 (" + after + "): 팀 스킬 " + afterSkills.size() + "개" + (env.hasTeamContext() ? ", 팀 원칙" : ""));
            return lines;
        }
        lines.add("팀 저장소 업데이트 (" + before + " → " + after + ")");
        for (String s : afterSkills) {
            if (!beforeSkills.contains(s)) {
                lines.add("새 팀 스킬: " + s);
            }
        }
        for (String s : beforeSkills) {
            if (!afterSkills.contains(s)) {
                lines.add("빠진 팀 스킬: " + s);
            }
        }
        String prefix = env.teamSkillsSource().startsWith(env.teamRepoDir().resolve("kit")) ? "kit/skills/" : "skills/";
        Git.Result r;
        try {
            r = Git.run(env.teamRepoDir(), "diff", "--name-only", before, after, "--", prefix);
        } catch (IOException e) {
            return lines;
        }
        if (r.ok()) {
            java.util.Set<String> changed = new java.util.TreeSet<String>();
            for (String f : r.out.split("\\R")) {
                if (f.startsWith(prefix) && f.length() > prefix.length()) {
                    String name = f.substring(prefix.length()).split("/")[0];
                    if (afterSkills.contains(name) && beforeSkills.contains(name)) {
                        changed.add(name);
                    }
                }
            }
            for (String name : changed) {
                lines.add("바뀐 팀 스킬: " + name);
            }
        }
        return lines;
    }

    /** 공용 스킬과 이름이 같아 팀 스킬로 대신 설치되는 것 */
    public static List<String> overrides(KitEnv env) throws IOException {
        List<String> both = new ArrayList<String>(Installer.skillNames(env.skillsSource()));
        java.util.Set<String> team = new java.util.TreeSet<String>(Installer.skillNames(env.teamSkillsSource()));
        for (java.nio.file.Path d : env.teamDirs()) {
            team.addAll(Installer.skillNames(KitEnv.skillsSourceOf(d)));
        }
        both.retainAll(team);
        return both;
    }
}
