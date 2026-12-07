package kit.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 오류 아카이브 (~/.kit/error-archive.jsonl): AI가 틀렸던 것과 실제 정답을 한 줄씩 쌓는다.
 * 대화 중 에이전트가 초안을 쓰고 사람이 고친 뒤 `kit archive add`로, 또는 화면의 "틀렸어요"로 남긴다.
 * 내 PC에만 저장한다. 팀 공유는 이슈 양식을 사람이 확인해서 직접 제출한다.
 */
public final class ErrorArchive {

    private static final ObjectMapper JSON = new ObjectMapper();
    static final int MAX = 2000;   // 칸마다 최대 글자 수

    private final Path file;

    public ErrorArchive(KitEnv env) {
        this.file = env.kitDir().resolve("error-archive.jsonl");
    }

    public Path file() {
        return file;
    }

    /** 한 건 저장. request·wrong·truth는 비어 있으면 안 된다 */
    public ObjectNode add(String skill, String project, String request, String wrong, String truth,
                          String evidence, String source, String session) throws IOException {
        for (String[] f : new String[][]{{"요청", request}, {"AI가 한 말", wrong}, {"실제 정답", truth}}) {
            if (f[1] == null || f[1].trim().isEmpty()) {
                throw new IllegalArgumentException(f[0] + "이(가) 비어 있어요");
            }
        }
        ObjectNode e = JSON.createObjectNode();
        e.put("time", Instant.now().toString());
        e.put("skill", clean(skill));
        e.put("project", clean(project));
        e.put("request", clean(request));
        e.put("wrong", clean(wrong));
        e.put("truth", clean(truth));
        e.put("evidence", clean(evidence));
        e.put("source", source == null ? "" : source);
        e.put("session", clean(session));
        Files.createDirectories(file.getParent());
        Files.write(file, (JSON.writeValueAsString(e) + "\n").getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return e;
    }

    /** 최근 것이 앞에 */
    public List<JsonNode> list() throws IOException {
        List<JsonNode> out = new ArrayList<JsonNode>();
        if (!Files.exists(file)) {
            return out;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.trim().isEmpty()) {
                continue;
            }
            try {
                out.add(JSON.readTree(line));
            } catch (IOException ignored) {
                // 깨진 줄은 건너뜀
            }
        }
        Collections.reverse(out);
        return out;
    }

    /** 아직 제출하지 않은 것 (최근 것이 앞에) */
    public List<JsonNode> unsent() throws IOException {
        List<JsonNode> out = new ArrayList<JsonNode>();
        for (JsonNode e : list()) {
            if (!e.hasNonNull("sent")) {
                out.add(e);
            }
        }
        return out;
    }

    /** 그 시각에 남긴 기록을 "제출함"으로 표시한다 (where: 이슈 주소, 또는 링크만 준 경우 "link") */
    public void markSent(String time, String where) throws IOException {
        if (!Files.exists(file)) {
            return;
        }
        StringBuilder b = new StringBuilder();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.trim().isEmpty()) {
                continue;
            }
            try {
                JsonNode n = JSON.readTree(line);
                if (n instanceof ObjectNode && time.equals(n.path("time").asText())) {
                    ((ObjectNode) n).put("sent", where);
                    ((ObjectNode) n).put("sentAt", Instant.now().toString());
                    line = JSON.writeValueAsString(n);
                }
            } catch (IOException ignored) {
                // 깨진 줄은 그대로 둔다
            }
            b.append(line).append('\n');
        }
        Files.write(file, b.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return t.length() > MAX ? t.substring(0, MAX) + "…" : t;
    }
}
