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
    void Codex_모델은_CLI가_받아_둔_목록에서_보이는_것만() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        assertTrue(AgentNames.codexModels(env).isEmpty(), "파일이 없으면 직접 입력만");
        Path f = tmp.resolve(".codex").resolve("models_cache.json");
        java.nio.file.Files.createDirectories(f.getParent());
        java.nio.file.Files.write(f, ("{\"models\":[{\"slug\":\"gpt-a\",\"display_name\":\"GPT-A\",\"visibility\":\"list\"},"
                + "{\"slug\":\"gpt-hidden\",\"visibility\":\"hide\"},{\"slug\":\"x & del\",\"visibility\":\"list\"}]}").getBytes("UTF-8"));
        assertEquals(java.util.Collections.singletonList(java.util.Arrays.asList("gpt-a", "GPT-A")), AgentNames.codexModels(env),
                "숨긴 모델과 명령으로 해석될 이름은 뺀다");
        java.nio.file.Files.write(f, "not json".getBytes("UTF-8"));
        assertTrue(AgentNames.codexModels(env).isEmpty());
    }

    @Test
    void 도구_기본_모델은_각_도구_설정에서_읽는다() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        assertTrue(AgentNames.toolDefaults(env).isEmpty(), "설정이 없으면 도구 기본으로 둔다");
        Path codex = tmp.resolve(".codex").resolve("config.toml");
        java.nio.file.Files.createDirectories(codex.getParent());
        java.nio.file.Files.write(codex, "# 설정\nmodel = \"gpt-6.2-astra\"\n[profiles.fast]\nmodel = \"gpt-mini\"\n".getBytes("UTF-8"));
        Path gemini = tmp.resolve(".gemini").resolve("settings.json");
        java.nio.file.Files.createDirectories(gemini.getParent());
        java.nio.file.Files.write(gemini, "{\"model\":{\"name\":\"flash\"}}".getBytes("UTF-8"));
        Path claude = tmp.resolve(".claude").resolve("settings.json");
        java.nio.file.Files.createDirectories(claude.getParent());
        java.nio.file.Files.write(claude, "{\"model\":\"x & del\"}".getBytes("UTF-8"));
        java.util.Map<String, String> d = AgentNames.toolDefaults(env);
        assertEquals("gpt-6.2-astra", d.get("codex"), "표 안의 model은 기본값이 아니다");
        assertEquals("flash", d.get("gemini"));
        assertFalse(d.containsKey("claude"), "이상한 이름은 보여 주지 않는다");
        java.nio.file.Files.write(codex, "[profiles.fast]\nmodel = \"gpt-mini\"\n".getBytes("UTF-8"));
        assertFalse(AgentNames.toolDefaults(env).containsKey("codex"));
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
