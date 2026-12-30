package kit.ui;

import kit.core.KitEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProfileTest {

    @TempDir Path tmp;

    @Test
    void iconIsSavedAndRead() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        Profile.save(env, "민재", "", "cat");
        Profile p = Profile.read(env);
        assertEquals("민재", p.name);
        assertEquals("cat", p.icon);
    }

    @Test
    void unknownIconIsRejected() {
        KitEnv env = new KitEnv(tmp, "unused");
        assertThrows(IllegalArgumentException.class, () -> Profile.save(env, "민재", "", "<script>"));
    }

    @Test
    void oldProfileWithoutIconStillReads() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        Files.createDirectories(env.kitDir());
        Files.write(Profile.file(env), "{\"name\":\"민재\",\"photo\":\"\"}".getBytes(StandardCharsets.UTF_8));
        Profile p = Profile.read(env);
        assertEquals("민재", p.name);
        assertEquals("", p.icon);
    }

    @Test
    void savingWithoutIconKeepsOldBehaviour() throws Exception {
        KitEnv env = new KitEnv(tmp, "unused");
        Profile.save(env, "민재", "");
        assertEquals("", Profile.read(env).icon);
    }
}
