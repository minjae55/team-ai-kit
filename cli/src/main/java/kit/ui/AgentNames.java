package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 화면에서 AI 도구를 부를 이름·아이콘과 기본 모델 (~/.kit/agent-names.json). 예: claude → "레고봇", robot, claude-opus-5-6.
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
                    String m = t.path("model").asText("");
                    try {
                        v.put("model", ChatRunner.checkModel(m));
                    } catch (IllegalArgumentException bad) {
                        v.put("model", "");   // 손으로 고친 파일의 잘못된 값은 도구 기본 모델로
                    }
                    out.put(tool, v);
                }
            }
        } catch (IOException e) {
            // 깨진 파일이면 기본 이름으로 보인다
        }
        return out;
    }

    /** 대화·태스크에서 모델을 따로 고르지 않았을 때 쓸 기본 모델. 정하지 않았으면 "" (도구 자체의 기본 모델) */
    /**
     * Codex CLI가 받아 둔 모델 목록(~/.codex/models_cache.json)에서 목록에 보이는(visibility=list) 것만 [이름, 표시 이름]으로.
     * 모델 이름을 키트에 박아 두면 금방 낡아서 CLI의 목록을 그대로 쓴다. 파일이 없거나 형식이 다르면 빈 목록(직접 입력)
     */
    public static List<List<String>> codexModels(KitEnv env) {
        List<List<String>> out = new ArrayList<List<String>>();
        java.nio.file.Path f = env.home().resolve(".codex").resolve("models_cache.json");
        try {
            com.fasterxml.jackson.databind.JsonNode root = JSON.readTree(f.toFile());
            com.fasterxml.jackson.databind.JsonNode list = root.isArray() ? root : root.path("models");
            for (com.fasterxml.jackson.databind.JsonNode m : list) {
                String slug = m.path("slug").asText("");
                if (!"list".equals(m.path("visibility").asText("list")) || slug.isEmpty() || !slug.matches("[A-Za-z0-9._:-]{1,80}") || slug.startsWith("-")) {
                    continue;
                }
                out.add(java.util.Arrays.asList(slug, m.path("display_name").asText(slug)));
                if (out.size() >= 20) {
                    break;
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            return new ArrayList<List<String>>();
        }
        return out;
    }

    public static String model(KitEnv env, String tool) {
        Map<String, String> v = read(env).get(tool);
        return v == null ? "" : v.get("model");
    }

    /** 기본 모델은 그대로 두고 이름·아이콘만 바꾼다 */
    public static void save(KitEnv env, String tool, String name, String icon) throws IOException {
        save(env, tool, name, icon, model(env, tool));
    }

    /** 한 도구의 이름(0~20자, 비우면 기본), 아이콘(비우거나 프로필과 같은 아이콘 이름), 기본 모델(비우면 도구 기본)을 저장한다 */
    public static void save(KitEnv env, String tool, String name, String icon, String model) throws IOException {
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
        String m = ChatRunner.checkModel(model);
        Map<String, Map<String, String>> all = read(env);
        Map<String, String> v = new LinkedHashMap<String, String>();
        v.put("name", n);
        v.put("icon", ic);
        v.put("model", m);
        all.put(tool, v);
        ObjectNode o = JSON.createObjectNode();
        for (Map.Entry<String, Map<String, String>> e : all.entrySet()) {
            ObjectNode t = o.putObject(e.getKey());
            t.put("name", e.getValue().get("name"));
            t.put("icon", e.getValue().get("icon"));
            t.put("model", e.getValue().get("model"));
        }
        Files.createDirectories(env.kitDir());
        Files.write(file(env), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(o));
    }
}
