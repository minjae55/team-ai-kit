package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 화면에서 AI 도구를 부를 이름과 아이콘 (~/.kit/agent-names.json). 예: claude → "레고봇", robot.
 * 이 PC의 화면에만 쓰고 AI 도구 설정은 바꾸지 않는다. 이름을 비우면 도구 이름(Claude Code)으로 돌아간다.
 */
public final class AgentNames {

    static final int MAX_NAME = 20;
    private static final ObjectMapper JSON = new ObjectMapper();

    private AgentNames() {
    }

    static Path file(KitEnv env) {
        return env.kitDir().resolve("agent-names.json");
    }

    /** 도구 → {name, icon}. 정한 적이 없으면 빈 맵 */
    public static Map<String, Map<String, String>> read(KitEnv env) {
        Map<String, Map<String, String>> out = new LinkedHashMap<String, Map<String, String>>();
        Path f = file(env);
        if (!Files.isRegularFile(f)) {
            return out;
        }
        try {
            JsonNode n = JSON.readTree(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
            for (String tool : AgentEvents.TOOLS) {
                JsonNode t = n.path(tool);
                if (t.isObject()) {
                    Map<String, String> v = new LinkedHashMap<String, String>();
                    v.put("name", t.path("name").asText(""));
                    String ic = t.path("icon").asText("");
                    v.put("icon", Profile.ICONS.contains(ic) ? ic : "");
                    out.put(tool, v);
                }
            }
        } catch (IOException e) {
            // 깨진 파일이면 기본 이름으로 보인다
        }
        return out;
    }

    /** 한 도구의 이름(0~20자, 비우면 기본)과 아이콘(비우거나 프로필과 같은 아이콘 이름)을 저장한다 */
    public static void save(KitEnv env, String tool, String name, String icon) throws IOException {
        if (tool == null || !AgentEvents.TOOLS.contains(tool)) {
            throw new IllegalArgumentException("모르는 AI 도구예요");
        }
        String n = name == null ? "" : name.trim().replaceAll("[\\p{Cntrl}]", "");
        if (n.length() > MAX_NAME) {
            throw new IllegalArgumentException("AI 이름은 " + MAX_NAME + "자까지 적어 주세요");
        }
        String ic = icon == null ? "" : icon.trim();
        if (!ic.isEmpty() && !Profile.ICONS.contains(ic)) {
            throw new IllegalArgumentException("없는 아이콘이에요");
        }
        Map<String, Map<String, String>> all = read(env);
        Map<String, String> v = new LinkedHashMap<String, String>();
        v.put("name", n);
        v.put("icon", ic);
        all.put(tool, v);
        ObjectNode o = JSON.createObjectNode();
        for (Map.Entry<String, Map<String, String>> e : all.entrySet()) {
            ObjectNode t = o.putObject(e.getKey());
            t.put("name", e.getValue().get("name"));
            t.put("icon", e.getValue().get("icon"));
        }
        Files.createDirectories(env.kitDir());
        Files.write(file(env), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(o));
    }
}
