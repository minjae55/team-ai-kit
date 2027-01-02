package kit.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentPermsTest {
    @TempDir
    Path kit;

    @Test
    void 정하지_않은_도구는_편집_테스트_자동_허용() {
        assertEquals("test", AgentPerms.of(kit, "codex"));
        assertEquals("test", AgentPerms.of(null, "claude"));
    }

    @Test
    void 도구마다_기본_권한을_따로_저장한다() throws Exception {
        AgentPerms.save(kit, "codex", "read");
        AgentPerms.save(kit, "gemini", "edit");
        assertEquals("read", AgentPerms.of(kit, "codex"));
        assertEquals("edit", AgentPerms.of(kit, "gemini"));
        assertEquals("test", AgentPerms.of(kit, "claude"));
    }

    @Test
    void 모르는_도구나_권한은_받지_않고_깨진_파일은_기본값() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> AgentPerms.save(kit, "gpt", "read"));
        assertThrows(IllegalArgumentException.class, () -> AgentPerms.save(kit, "claude", "root"));
        Files.write(AgentPerms.file(kit), "{깨짐".getBytes(StandardCharsets.UTF_8));
        assertEquals("test", AgentPerms.of(kit, "claude"));
    }
}
