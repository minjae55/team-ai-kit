package kit.command;

import kit.core.KitEnv;
import kit.core.Usage;
import kit.ui.Ratings;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.time.Instant;
import java.util.concurrent.Callable;

/**
 * 방금 쓴 스킬이 도움이 됐는지 남긴다 (~/.kit/ratings.json, 내 PC에만).
 * 화면을 열지 않아도 되게, 스킬을 마친 AI가 사람에게 한 번 묻고 대답을 이 명령으로 남긴다.
 */
@Command(name = "rate", description = "방금 쓴 스킬이 도움이 됐는지 남긴다 (내 PC에만 저장)")
public class RateCommand extends Common implements Callable<Integer> {

    @Parameters(index = "0", paramLabel = "스킬", description = "스킬 이름 (예: project-map)")
    String skill;

    @Parameters(index = "1", paramLabel = "평가", description = "up(좋음) / down(별로) / wrong(틀림)")
    String rating;

    @Option(names = "--note", description = "한 줄 메모. 틀림이면 실제 정답")
    String note;

    @Option(names = "--session", description = "세션 id (없으면 그 스킬의 가장 최근 사용 기록에서 찾음)")
    String session;

    @Override
    public Integer call() throws Exception {
        String r = normalize(rating);
        if (r == null) {
            stdout.println("평가는 up(좋음), down(별로), wrong(틀림) 중 하나로 주세요: " + rating);
            return 2;
        }
        String name = skill.replaceFirst("^/", "");
        int colon = name.lastIndexOf(':');
        if (colon >= 0) {
            name = name.substring(colon + 1);
        }
        KitEnv env = env();
        String s = session;
        if (s == null || s.isEmpty()) {
            s = new Usage(env).lastSession(name);
        }
        if (s == null || s.isEmpty()) {
            s = "cli-" + Instant.now().toString();   // 사용 기록이 없는 도구(Codex·Gemini 등)에서 쓴 경우
        }
        String n = note == null ? "" : note.substring(0, Math.min(note.length(), 300));
        new Ratings(env).rate(s, name, r, n);
        stdout.println("평가를 남겼습니다: " + name + " " + label(r) + " (~/.kit/ratings.json)");
        return 0;
    }

    static String normalize(String v) {
        if (v == null) {
            return null;
        }
        switch (v.trim().toLowerCase()) {
            case "up": case "good": case "좋음": case "도움됨":
                return "up";
            case "down": case "bad": case "별로":
                return "down";
            case "wrong": case "틀림":
                return "wrong";
            default:
                return null;
        }
    }

    static String label(String r) {
        return "up".equals(r) ? "좋음" : "down".equals(r) ? "별로" : "틀림";
    }
}
