package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 스킬을 쓴 결과에 대한 내 평가 (~/.kit/ratings.json).
 * rating: up(도움됨) / down(별로) / wrong(AI가 틀림, note에 실제 원인)
 * 지금은 내 PC에만 저장한다. 팀 집계는 사용 기록을 모으는 3단계 이후.
 */
public final class Ratings {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;

    public Ratings(KitEnv env) {
        this.file = env.kitDir().resolve("ratings.json");
    }

    public ObjectNode all() throws IOException {
        if (!Files.exists(file)) {
            return JSON.createObjectNode();
        }
        JsonNode n = JSON.readTree(file.toFile());
        return n instanceof ObjectNode ? (ObjectNode) n : JSON.createObjectNode();
    }

    public void rate(String session, String skill, String rating, String note) throws IOException {
        rate(session, skill, rating, note, "");
    }

    /** request: 틀린 답이 나온 요청 (세션 안 여러 요청 중 사람이 고른 것) */
    public void rate(String session, String skill, String rating, String note, String request) throws IOException {
        ObjectNode all = all();
        ObjectNode r = JSON.createObjectNode();
        r.put("skill", skill == null ? "" : skill);
        r.put("rating", rating);
        r.put("note", note == null ? "" : note);
        if (request != null && !request.isEmpty()) {
            r.put("request", request);
        }
        r.put("time", Instant.now().toString());
        all.set(session, r);
        Files.createDirectories(file.getParent());
        JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), all);
    }

    /** 고칠 것: 별로·틀림 평가 중 아직 "고쳤음" 표시가 없는 것 (세션 id → 평가). 오래된 것부터 */
    public Map<String, JsonNode> open() throws IOException {
        java.util.List<Map.Entry<String, JsonNode>> list = new java.util.ArrayList<Map.Entry<String, JsonNode>>();
        Iterator<Map.Entry<String, JsonNode>> it = all().fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            JsonNode r = e.getValue();
            String rating = r.path("rating").asText("");
            if (("down".equals(rating) || "wrong".equals(rating)) && !r.hasNonNull("resolved")
                    && !r.path("skill").asText("").isEmpty()) {
                list.add(e);
            }
        }
        list.sort((a, b) -> a.getValue().path("time").asText("").compareTo(b.getValue().path("time").asText("")));
        Map<String, JsonNode> out = new LinkedHashMap<String, JsonNode>();
        for (Map.Entry<String, JsonNode> e : list) {
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    /** 그 스킬의 고칠 것을 모두 "고쳤음"으로 표시한다. 표시한 수를 돌려준다 (평가 기록은 지우지 않음) */
    public int resolve(String skill) throws IOException {
        ObjectNode all = all();
        int n = 0;
        for (String session : open().keySet()) {
            ObjectNode r = (ObjectNode) all.get(session);
            if (skill.equals(r.path("skill").asText())) {
                r.put("resolved", Instant.now().toString());
                n++;
            }
        }
        if (n > 0) {
            JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), all);
        }
        return n;
    }

    /** 스킬별 [up, down(wrong 포함)] */
    public Map<String, int[]> bySkill() throws IOException {
        Map<String, int[]> out = new LinkedHashMap<String, int[]>();
        ObjectNode all = all();
        Iterator<Map.Entry<String, JsonNode>> it = all.fields();
        while (it.hasNext()) {
            JsonNode r = it.next().getValue();
            String skill = r.path("skill").asText("");
            if (skill.isEmpty()) {
                continue;
            }
            int[] c = out.get(skill);
            if (c == null) {
                c = new int[2];
                out.put(skill, c);
            }
            if ("up".equals(r.path("rating").asText())) {
                c[0]++;
            } else {
                c[1]++;
            }
        }
        return out;
    }
}
