package kit.ui;

import kit.core.KitEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentNamesTest {

    @TempDir Path tmp;

    @Test
    void 도구마다_이름과_아이콘을_따로_저장한다() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        assertTrue(AgentNames.read(env).isEmpty());
        AgentNames.save(env, "claude", " 레고봇 ", "robot");
        AgentNames.save(env, "codex", "코덱스", "");
        assertEquals("레고봇", AgentNames.read(env).get("claude").get("name"));
        assertEquals("robot", AgentNames.read(env).get("claude").get("icon"));
        assertEquals("코덱스", AgentNames.read(env).get("codex").get("name"));
        assertFalse(Profile.file(env).toFile().exists(), "내 프로필 파일은 건드리지 않는다");
    }

    @Test
    void 기본_모델은_이름만_바꿔도_남는다() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        assertEquals("", AgentNames.model(env, "claude"));
        AgentNames.save(env, "claude", "레고봇", "robot", "claude-opus-5-6");
        AgentNames.save(env, "claude", "새이름", "cat");
        assertEquals("claude-opus-5-6", AgentNames.model(env, "claude"));
        assertEquals("", AgentNames.model(env, "codex"));
        assertThrows(IllegalArgumentException.class, () -> AgentNames.save(env, "claude", "a", "", "x & del"));
    }

    @Test
    void 모르는_도구와_아이콘_긴_이름은_막는다() {
        KitEnv env = new KitEnv(tmp, "unused");
        assertThrows(IllegalArgumentException.class, () -> AgentNames.save(env, "gpt", "a", ""));
        assertThrows(IllegalArgumentException.class, () -> AgentNames.save(env, "claude", "a", "<x>"));
        assertThrows(IllegalArgumentException.class, () -> AgentNames.save(env, "claude", "가나다라마바사아자차카타파하가나다라마바사", ""));
    }
}
