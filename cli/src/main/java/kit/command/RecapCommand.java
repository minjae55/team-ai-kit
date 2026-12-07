package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import kit.core.Installer;
import kit.core.KitEnv;
import kit.core.Usage;
import kit.ui.Ratings;
import kit.ui.UiData;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * 지난 7일 스킬 사용·평가 한 줄 요약. 화면을 열지 않아도 효과를 보게 하려고 만든다.
 * 세션 시작 훅(kit sync --quiet)과 대화 중 훅(kit recap --hook)이 몇 시간에 한 번 이 줄을 출력하고, AI가 그 답변 앞에 보여 준다.
 */
@Command(name = "recap", description = "지난 7일 스킬 사용과 평가를 한 줄로 보여 준다")
public class RecapCommand extends Common implements Callable<Integer> {

    static final int DAYS = 7;

    @Option(names = "--days", description = "며칠 동안을 볼지 (기본 7)")
    int days = DAYS;

    @Option(names = "--hook", hidden = true, description = "훅용: 몇 시간에 한 번만 출력")
    boolean hook;

    @Override
    public Integer call() throws Exception {
        if (hook) {
            if (System.getenv("KIT_EVAL_FIXTURES") == null) {   // eval 세션에는 요약을 섞지 않는다
                printIfDue(env(), stdout);
            }
            return 0;
        }
        String line = line(env(), days);
        stdout.println(line == null ? "아직 스킬 사용 기록이 없습니다 (Claude Code에서 kit auto on 이면 자동으로 쌓입니다)" : line);
        return 0;
    }

    /** 요약을 다시 보여 주는 간격 (시간). 대화 중 훅의 find -mmin 값과 같아야 한다 */
    public static final int EVERY_HOURS = 4;

    /** 훅용: 마지막으로 보여 준 지 EVERY_HOURS 시간이 지났을 때만 출력한다. 실패해도 조용히 넘긴다 */
    static void printIfDue(KitEnv env, PrintStream out) {
        try {
            Path mark = env.kitDir().resolve("recap-shown");
            if (Files.exists(mark) && Files.getLastModifiedTime(mark).toInstant()
                    .isAfter(Instant.now().minus(Duration.ofHours(EVERY_HOURS)))) {
                return;
            }
            String line = line(env, DAYS);
            if (line != null) {
                out.println(line);
            }
            // 기록이 없어도 표시를 남긴다: 대화 중 훅이 매번 kit 을 띄우지 않게
            Files.createDirectories(mark.getParent());
            Files.write(mark, Instant.now().toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            // 요약 실패는 세션을 방해하지 않는다
        }
    }

    /** 기록이 하나도 없으면 null */
    static String line(KitEnv env, int days) throws IOException {
        Usage usage = new Usage(env);
        Usage.Summary sum = usage.summary(days);
        Map<String, List<JsonNode>> todo = TodoCommand.bySkill(new Ratings(env));
        if (sum.firstRecord == null && todo.isEmpty()) {
            return null;
        }
        StringBuilder b = new StringBuilder("[팀 AI 키트] 지난 " + days + "일: 팀 스킬 " + sum.total + "번");

        List<Map.Entry<String, Usage.Stat>> used = new ArrayList<Map.Entry<String, Usage.Stat>>();
        for (Map.Entry<String, Usage.Stat> e : sum.bySkill.entrySet()) {
            if (e.getValue().count > 0) {
                used.add(e);
            }
        }
        used.sort((x, y) -> y.getValue().count - x.getValue().count);
        if (!used.isEmpty()) {
            b.append(" (");
            for (int i = 0; i < Math.min(3, used.size()); i++) {
                b.append(i > 0 ? ", " : "").append(UiData.skillName(env, used.get(i).getKey())).append(' ').append(used.get(i).getValue().count);
            }
            b.append(used.size() > 3 ? " 외)" : ")");
        }

        // 평가: 기간 안에 남긴 것만
        int up = 0, down = 0, wrong = 0;
        Set<String> rated = new java.util.HashSet<String>();
        Instant since = Instant.now().minus(Duration.ofDays(days));
        Iterator<Map.Entry<String, JsonNode>> it = new Ratings(env).all().fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            rated.add(e.getKey());
            try {
                if (Instant.parse(e.getValue().path("time").asText()).isBefore(since)) {
                    continue;
                }
            } catch (RuntimeException bad) {
                continue;
            }
            String r = e.getValue().path("rating").asText("");
            if ("up".equals(r)) {
                up++;
            } else if ("wrong".equals(r)) {
                wrong++;
            } else {
                down++;
            }
        }
        b.append(" · 평가 좋음 ").append(up).append(" 별로 ").append(down).append(" 틀림 ").append(wrong);
        int unrated = 0;
        for (String s : usage.sessions(days)) {
            if (!rated.contains(s)) {
                unrated++;
            }
        }
        if (unrated > 0) {
            b.append(" (평가 안 한 대화 ").append(unrated).append("개)");
        }

        // 안 쓴 스킬: 기록이 그 기간보다 길게 쌓였을 때만 말할 수 있다
        if (sum.coversDays(days)) {
            List<String> unused = new ArrayList<String>();
            for (String s : new Installer(env, null, true).repoSkills()) {
                Usage.Stat st = sum.bySkill.get(s);
                if (st == null || st.count == 0) {
                    unused.add(UiData.skillName(env, s));
                }
            }
            if (!unused.isEmpty()) {
                b.append(" · 안 쓴 스킬 ").append(unused.size()).append("개");
                if (unused.size() <= 3) {
                    b.append(" (").append(String.join(", ", unused)).append(')');
                }
            }
        }
        // 고칠 것: 기간과 무관하게 아직 안 고친 별로·틀림 (화면 대신 이 줄로 알린다)
        if (!todo.isEmpty()) {
            int n = 0;
            List<String> parts = new ArrayList<String>();
            for (Map.Entry<String, List<JsonNode>> e : todo.entrySet()) {
                n += e.getValue().size();
                if (parts.size() < 3) {
                    parts.add(UiData.skillName(env, e.getKey()) + "(" + TodoCommand.counts(e.getValue()) + ")");
                }
            }
            b.append("\n[팀 AI 키트] 고칠 것 ").append(n).append("개: ").append(String.join(", ", parts))
                    .append(todo.size() > 3 ? " 외" : "").append(" — \"고칠 것 보여줘\"라고 하면 자세히");
        }
        return b.toString();
    }
}
