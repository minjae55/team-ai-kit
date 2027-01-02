package kit.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.type.TypeReference;

import kit.core.KitEnv;

/**
 * 브라우저 저장소(포트마다 따로)에만 두면 화면 포트가 바뀔 때 사라지는 화면 설정을 ~/.kit/ui-prefs.json 에도 둔다.
 * 첫 화면 선택, 직접 넣은 프로젝트, 고른 프로젝트처럼 잃으면 "다시 처음부터"가 되는 것만.
 */
final class UiPrefs {
    private UiPrefs() {
    }

    static final Set<String> KEYS = new HashSet<String>(Arrays.asList("kitOnboard", "tkProjs", "kitCtx", "tkProj", "monDir", "chatDir", "tkHidden"));
    static final int MAX = 20000;

    static Path file(KitEnv env) {
        return env.kitDir().resolve("ui-prefs.json");
    }

    static Map<String, String> read(KitEnv env) {
        Path f = file(env);
        if (!Files.isRegularFile(f)) {
            return new LinkedHashMap<String, String>();
        }
        try {
            Map<String, String> m = WorkspaceStore.JSON.readValue(f.toFile(), new TypeReference<LinkedHashMap<String, String>>() { });
            m.keySet().retainAll(KEYS);
            return m;
        } catch (IOException e) {
            return new LinkedHashMap<String, String>();
        }
    }

    static synchronized void save(KitEnv env, String key, String value) throws IOException {
        if (!KEYS.contains(key)) {
            throw new IllegalArgumentException("저장하지 않는 설정이에요");
        }
        if (value != null && value.length() > MAX) {
            throw new IllegalArgumentException("설정이 너무 길어요");
        }
        Map<String, String> m = read(env);
        if (value == null || value.isEmpty()) {
            m.remove(key);
        } else {
            m.put(key, value);
        }
        Files.createDirectories(file(env).getParent());
        Files.write(file(env), WorkspaceStore.JSON.writeValueAsString(m).getBytes(StandardCharsets.UTF_8));
    }
}
