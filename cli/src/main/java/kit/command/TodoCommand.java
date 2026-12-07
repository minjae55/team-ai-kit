package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import kit.core.KitEnv;
import kit.ui.Ratings;
import kit.ui.UiData;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * 고칠 것: 별로·틀림 평가가 저절로 쌓인 스킬 개선 할 일 목록 (~/.kit/ratings.json 에서 만든다).
 * 화면을 열지 않고 대화로 본다: "고칠 것 보여줘" → kit todo, "다 고쳤어" → kit todo --done <스킬>.
 */
@Command(name = "todo", description = "고칠 것: 별로·틀림 평가가 쌓인 스킬 목록을 보거나, 고친 스킬을 지운다")
public class TodoCommand extends Common implements Callable<Integer> {

    @Option(names = "--done", paramLabel = "스킬", description = "고친 스킬: 그 스킬의 고칠 것을 모두 완료로 표시")
    String done;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        Ratings ratings = new Ratings(env);
        if (done != null) {
            String id = done.replaceFirst("^/", "");
            int n = ratings.resolve(id);
            stdout.println(n == 0 ? "고칠 것이 없습니다: " + UiData.skillName(env, id)
                    : "완료로 표시했습니다: " + UiData.skillName(env, id) + " " + n + "건");
            return 0;
        }
        Map<String, List<JsonNode>> bySkill = bySkill(ratings);
        if (bySkill.isEmpty()) {
            stdout.println("고칠 것이 없습니다");
            return 0;
        }
        int total = 0;
        for (List<JsonNode> l : bySkill.values()) {
            total += l.size();
        }
        stdout.println("고칠 것 " + total + "개");
        for (Map.Entry<String, List<JsonNode>> e : bySkill.entrySet()) {
            stdout.println();
            stdout.println(UiData.skillName(env, e.getKey()) + " (" + e.getKey() + ") — " + counts(e.getValue()));
            for (JsonNode r : e.getValue()) {
                String note = r.path("note").asText("");
                stdout.println("  - " + r.path("time").asText("").replaceFirst("T.*", "") + " "
                        + RateCommand.label(r.path("rating").asText()) + (note.isEmpty() ? "" : ": " + note));
            }
        }
        stdout.println();
        stdout.println("고친 뒤: kit todo --done <스킬>");
        return 0;
    }

    /** 스킬별 고칠 것 (스킬 순서는 처음 생긴 순) */
    static Map<String, List<JsonNode>> bySkill(Ratings ratings) throws IOException {
        Map<String, List<JsonNode>> out = new LinkedHashMap<String, List<JsonNode>>();
        for (JsonNode r : ratings.open().values()) {
            out.computeIfAbsent(r.path("skill").asText(), k -> new ArrayList<JsonNode>()).add(r);
        }
        return out;
    }

    /** "틀림 2, 별로 1" */
    static String counts(List<JsonNode> items) {
        int wrong = 0, down = 0;
        for (JsonNode r : items) {
            if ("wrong".equals(r.path("rating").asText())) {
                wrong++;
            } else {
                down++;
            }
        }
        List<String> parts = new ArrayList<String>();
        if (wrong > 0) {
            parts.add("틀림 " + wrong);
        }
        if (down > 0) {
            parts.add("별로 " + down);
        }
        return String.join(", ", parts);
    }
}
