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
@Command(name = "recap", description = "지난 7일 스킬 사용과, 스킬을 쓴 대화에서 바로잡은 횟수를 한 줄로 보여 준다")
public class RecapCommand extends Common implements Callable<Integer> {

    static final int DAYS = 7;

    @Option(names = "--days", description = "며칠 동안을 볼지 (기본 7)")
    int days = DAYS;

    @Option(names = "--effect", description = "효과 추정: 스킬이 맞는 요청에서 실제로 썼는지(놓친 스킬), 쓴 대화와 안 쓴 대화의 교정 비율·길이 (기본 30일)")
    boolean effect;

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
        if (effect) {
            stdout.println(Effect.line(env(), days == DAYS ? EFFECT_DAYS : days));
            stdout.println("추정이에요: 작업 종류가 달라 정확한 실험은 아니에요. 놓친 스킬은 설명(description)이나 patterns.json 낱말을 고칠 신호예요");
            return 0;
        }
        String line = line(env(), days);
        stdout.println(line == null ? "아직 스킬 사용 기록이 없습니다 (Claude Code에서 kit auto on 이면 자동으로 쌓입니다)" : line);
        return 0;
    }

    /** 요약을 다시 보여 주는 간격 (시간). 대화 중 훅의 find -mmin 값과 같아야 한다 */
    public static final int EVERY_HOURS = 24;   // 하루 한 번 (예전 4시간은 너무 자주 뜸)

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
            String eff = effectHint(env);
            if (eff != null) {
                out.println(eff);
            }
            String hint = candidatesHint(env);
            if (hint != null) {
                out.println(hint);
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
        int unsentErrors = new kit.core.ErrorArchive(env).unsent().size();
        if (sum.firstRecord == null && todo.isEmpty() && unsentErrors == 0) {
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
        Instant since = Instant.now().minus(Duration.ofDays(days));
        Iterator<Map.Entry<String, JsonNode>> it = new Ratings(env).all().fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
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
        // 묻지 않고 행동으로: 스킬을 쓴 대화에서 사람이 바로잡았는지 (Claude Code 대화 기록이 있을 때만)
        try {
            String corrected = Effect.corrected(env, Effect.measure(env, days));
            if (corrected != null) {
                b.append(" · ").append(corrected);
            }
        } catch (IOException | RuntimeException ignored) {
            // 대화 기록을 못 읽으면 이 부분만 뺀다
        }
        // 사람이 먼저 남긴 평가가 있을 때만
        if (up + down + wrong > 0) {
            b.append(" · 남긴 평가");
            if (up > 0) b.append(" 좋음 ").append(up);
            if (down > 0) b.append(" 별로 ").append(down);
            if (wrong > 0) b.append(" 틀림 ").append(wrong);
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
        if (unsentErrors > 0) {
            b.append("\n[팀 AI 키트] 제출 안 한 오류 ").append(unsentErrors)
                    .append("개 — \"오류 제출해줘\"라고 하면 키트 저장소에 이슈로 올려요");
        }
        return b.toString();
    }

    /** 일주일에 한 번: 팀 스킬 없이 한 대화가 많으면 스킬 후보 찾기를 권한다 */
    static String candidatesHint(KitEnv env) {
        try {
            Path mark = env.kitDir().resolve("candidates-shown");
            if (Files.exists(mark) && Files.getLastModifiedTime(mark).toInstant()
                    .isAfter(Instant.now().minus(Duration.ofDays(7)))) {
                return null;
            }
            int n = CandidatesCommand.withoutTeamSkill(env, 30).size();
            Files.createDirectories(mark.getParent());
            Files.write(mark, Instant.now().toString().getBytes(StandardCharsets.UTF_8));
            if (n < CANDIDATE_MIN) {
                return null;
            }
            return "[팀 AI 키트] 최근 30일 팀 스킬 없이 한 대화 " + n + "개 — \"스킬 후보 찾아줘\"라고 하면 자주 시키는 일을 찾아요";
        } catch (Exception e) {
            return null;
        }
    }

    static final int EFFECT_DAYS = 30;

    /** 일주일에 한 번: 지난 30일 효과 추정 한 줄 */
    public static String effectHint(KitEnv env) {
        try {
            Path mark = env.kitDir().resolve("effect-shown");
            if (Files.exists(mark) && Files.getLastModifiedTime(mark).toInstant()
                    .isAfter(Instant.now().minus(Duration.ofDays(7)))) {
                return null;
            }
            Files.createDirectories(mark.getParent());
            Files.write(mark, Instant.now().toString().getBytes(StandardCharsets.UTF_8));
            Effect.Result r = Effect.measure(env, EFFECT_DAYS);
            return r.sessions < Effect.MIN_SESSIONS ? null : Effect.line(env, EFFECT_DAYS);
        } catch (Exception e) {
            return null;
        }
    }

    /** 이보다 적으면 스킬 후보를 권하지 않는다 */
    static final int CANDIDATE_MIN = 10;
}
