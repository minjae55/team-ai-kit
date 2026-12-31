package kit.ui;

import kit.core.KitEnv;
import kit.core.LockFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UiDataSkillsTest {
    @TempDir
    Path tmp;

    private static void skill(Path dir, String name) throws Exception {
        Files.createDirectories(dir.resolve(name));
        Files.write(dir.resolve(name).resolve("SKILL.md"), ("---\nname: " + name + "\ndescription: " + name + " 설명\n---\n본문\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void skillsShowWhereTheyComeFrom() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        skill(env.skillsSource(), "debugging");
        skill(env.skillsSource(), "code-review");
        skill(env.teamRepoDir().resolve("skills"), "code-review");   // 같은 이름이면 팀 것이 쓰인다
        skill(env.teamRepoDir().resolve("skills"), "pay-debug");
        Map<String, String> source = new java.util.TreeMap<String, String>();
        for (Map<String, Object> s : new UiData(env).skills(null)) {
            source.put((String) s.get("name"), (String) s.get("source"));
        }
        assertEquals("kit", source.get("debugging"));
        assertEquals("team", source.get("code-review"));
        assertEquals("team", source.get("pay-debug"));
    }

    @Test
    void personalSkillsAreOnlyTheOnesKitDidNotInstall() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        Path claude = tmp.resolve(".claude").resolve("skills");
        skill(claude, "debugging");   // 키트가 깐 것
        skill(claude, "my-notes");    // 내가 직접 둔 것
        LockFile lock = new LockFile();
        lock.tool("claude").skills.add("debugging");
        List<Map<String, Object>> mine = new UiData(env).personalSkills(lock);
        assertEquals(1, mine.size());
        assertEquals("my-notes", mine.get(0).get("name"));
        assertEquals(Arrays.asList("Claude Code"), mine.get(0).get("tools"));
    }
}
