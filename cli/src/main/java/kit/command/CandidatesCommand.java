package kit.command;

import kit.core.Installer;
import kit.core.KitEnv;
import kit.ui.SessionLog;
import kit.ui.UiData;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * 스킬 후보 찾기: 최근 AI 대화 중 팀 스킬을 쓰지 않은 대화의 첫 요청을 보여 준다.
 * 묶는 일은 이 출력을 읽은 AI가 한다 ("스킬 후보 찾아줘"). 요청 내용은 이 PC 밖으로 나가지 않는다.
 */
@Command(name = "candidates", description = "스킬 후보 찾기: 최근 팀 스킬 없이 한 AI 대화의 첫 요청을 보여 준다 (이 PC의 Claude Code 기록)")
public class CandidatesCommand extends Common implements Callable<Integer> {

    @Option(names = "--days", description = "며칠 동안 (기본 30)")
    int days = 30;

    @Option(names = "--limit", description = "최대 몇 개 (기본 80)")
    int limit = 80;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        List<SessionLog.Session> list = withoutTeamSkill(env, days);
        if (list.isEmpty()) {
            stdout.println("최근 " + days + "일 동안 팀 스킬 없이 한 대화가 없습니다");
            return 0;
        }
        stdout.println("최근 " + days + "일 동안 팀 스킬 없이 한 대화 " + list.size() + "개의 첫 요청 (최근 순)");
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            SessionLog.Session s = list.get(i);
            String text = s.title.isEmpty() ? s.firstPrompt : s.title;
            stdout.println("- " + s.start.replaceFirst("T.*", "") + " [" + s.project + "] " + UiData.summarizePrompt(text, 80));
        }
        stdout.println();
        stdout.println("비슷한 일끼리 묶어서 3번 이상 반복된 것만 스킬 후보로 보여 주세요. 이미 있는 팀 스킬로 할 수 있는 일은 빼 주세요.");
        stdout.println("제안하려면 (사람이 응이라고 한 뒤): kit propose --task \"…\" --how \"…\" --done \"…\"");
        return 0;
    }

    /** 임시 폴더에서 연 대화(키트·도구의 확인용), 한 마디짜리 시험 대화는 뺀다 */
    static boolean noise(SessionLog.Session s) {
        String path = s.projectPath.replace('\\', '/').toLowerCase();
        if (path.startsWith("/tmp/") || path.startsWith("/private/tmp/") || path.startsWith("/private/var/folders/")
                || path.startsWith("/var/folders/") || path.contains("/appdata/local/temp/")) {
            return true;
        }
        String text = (s.title.isEmpty() ? s.firstPrompt : s.title).trim();
        return s.prompts <= 1 && s.toolUses == 0 && text.length() < 15;
    }

    /** 최근 days일 대화 중 팀 스킬을 하나도 안 쓴 것 */
    static List<SessionLog.Session> withoutTeamSkill(KitEnv env, int days) throws IOException {
        List<String> team = new Installer(env, null, true).repoSkills();
        List<SessionLog.Session> out = new ArrayList<SessionLog.Session>();
        for (SessionLog.Session s : SessionLog.recent(env.home().resolve(".claude").resolve("projects"), days, env.sessionCache())) {
            boolean used = false;
            for (String k : s.skills) {
                if (team.contains(k.substring(k.lastIndexOf(':') + 1))) {
                    used = true;
                }
            }
            if (!used && !noise(s)) {
                out.add(s);
            }
        }
        return out;
    }
}
