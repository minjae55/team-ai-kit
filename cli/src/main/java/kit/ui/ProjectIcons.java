package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** 프로젝트마다 고른 아이콘(화면의 그림 키 또는 이모지 하나). 내 PC의 ~/.kit/project-icons.json {경로: 아이콘} */
public final class ProjectIcons {
    private static final ObjectMapper JSON = new ObjectMapper();

    private ProjectIcons() {
    }

    static Path file(KitEnv env) {
        return env.kitDir().resolve("project-icons.json");
    }

    public static Map<String, String> read(KitEnv env) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        try {
            Path f = file(env);
            if (Files.isRegularFile(f)) {
                JsonNode n = JSON.readTree(f.toFile());
                for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext(); ) {
                    Map.Entry<String, JsonNode> e = it.next();
                    out.put(e.getKey(), e.getValue().asText(""));
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 못 읽으면 기본 아이콘
        }
        return out;
    }

    /** 빈 아이콘은 지운다 */
    public static Map<String, String> save(KitEnv env, String dir, String icon) throws IOException {
        String i = icon == null ? "" : icon.trim();
        if (!i.matches("[a-z][a-z0-9-]{0,19}") && i.codePointCount(0, i.length()) > 4) {   // 그림 키(cart, rocket…) 또는 이모지 하나
            throw new IllegalArgumentException("없는 아이콘이에요");
        }
        Map<String, String> m = read(env);
        if (i.isEmpty()) {
            m.remove(dir);
        } else {
            m.put(dir, i);
        }
        ObjectNode o = JSON.createObjectNode();
        for (Map.Entry<String, String> e : m.entrySet()) {
            o.put(e.getKey(), e.getValue());
        }
        Files.createDirectories(env.kitDir());
        Files.write(file(env), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(o));
        return m;
    }
}
