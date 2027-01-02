package kit.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;

/** AI 도구마다 새 태스크에 쓸 기본 권한 (~/.kit/agent-perms.json). 태스크마다 바꾼 권한은 그 태스크에만 남는다 */
final class AgentPerms {
    private AgentPerms() {
    }

    static final List<String> MODES = Arrays.asList("read", "edit", "test", "all");
    static final String DEFAULT = "test";

    static Path file(Path kitDir) {
        return kitDir.resolve("agent-perms.json");
    }

    static Map<String, String> read(Path kitDir) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (String t : AgentEvents.TOOLS) {
            out.put(t, DEFAULT);
        }
        if (kitDir == null || !Files.isRegularFile(file(kitDir))) {
            return out;
        }
        try {
            Map<String, String> m = WorkspaceStore.JSON.readValue(file(kitDir).toFile(), new TypeReference<LinkedHashMap<String, String>>() { });
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (out.containsKey(e.getKey()) && MODES.contains(e.getValue())) {
                    out.put(e.getKey(), e.getValue());
                }
            }
        } catch (IOException ignored) {
            // 깨진 파일이면 기본값
        }
        return out;
    }

    static String of(Path kitDir, String agent) {
        String v = read(kitDir).get(agent == null || agent.isEmpty() ? "claude" : agent);
        return v == null ? DEFAULT : v;
    }

    static synchronized void save(Path kitDir, String agent, String mode) throws IOException {
        if (!AgentEvents.TOOLS.contains(agent)) {
            throw new IllegalArgumentException("모르는 AI 도구예요");
        }
        if (!MODES.contains(mode)) {
            throw new IllegalArgumentException("모르는 권한이에요");
        }
        Map<String, String> m = read(kitDir);
        m.put(agent, mode);
        Files.createDirectories(kitDir);
        Files.write(file(kitDir), WorkspaceStore.JSON.writeValueAsString(m).getBytes(StandardCharsets.UTF_8));
    }
}
