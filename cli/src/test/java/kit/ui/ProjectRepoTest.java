package kit.ui;

import kit.core.Git;
import kit.core.KitEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectRepoTest {

    @TempDir Path tmp;

    private static void fakeRepo(Path dir, String origin) throws Exception {
        Files.createDirectories(dir.resolve(".git"));
        Files.write(dir.resolve(".git").resolve("config"), ("[core]\n\tbare = false\n[remote \"upstream\"]\n\turl = https://github.com/other/x.git\n"
                + "[remote \"origin\"]\n\turl = " + origin + "\n\tfetch = +refs/heads/*:refs/remotes/origin/*\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void 브라우저_주소도_저장소_이름으로_읽고_아니면_막는다() {
        assertEquals("acme/shop", ProjectRepo.requireFullName("github.com/acme/shop/tree/main?tab=readme"));
        assertThrows(IllegalArgumentException.class, () -> ProjectRepo.requireFullName("https://gitlab.com/acme/shop"));
    }

    @Test
    void 흔한_위치에_받아_둔_같은_저장소를_찾는다_origin만_본다() throws Exception {
        KitEnv env = new KitEnv(tmp, "x");
        fakeRepo(tmp.resolve("IdeaProjects").resolve("my-shop"), "git@github.com:Acme/Shop.git");
        fakeRepo(tmp.resolve("IdeaProjects").resolve("fork"), "https://github.com/me/other.git");
        ProjectRepo r = new ProjectRepo(env);
        assertEquals(tmp.resolve("IdeaProjects").resolve("my-shop").toAbsolutePath().normalize(), r.findLocal("acme/shop", Collections.<String>emptyList()));
        assertNull(r.findLocal("acme/none", Collections.<String>emptyList()));
    }

    @Test
    void 연결한_폴더가_흔한_위치가_아니어도_찾는다() throws Exception {
        Path odd = tmp.resolve("D").resolve("work").resolve("shop");
        fakeRepo(odd, "https://github.com/acme/shop");
        assertEquals(odd.toAbsolutePath().normalize(), new ProjectRepo(new KitEnv(tmp, "x")).findLocal("acme/shop", Collections.singletonList(odd.toString())));
    }

    @Test
    void 관리_폴더에_받고_비어_있지_않으면_덮어쓰지_않는다() throws Exception {
        Path src = tmp.resolve("src");
        Files.createDirectories(src);
        Git.runOrThrow(src, "init", "--quiet");
        Files.write(src.resolve("README.md"), "hi".getBytes(StandardCharsets.UTF_8));
        Git.runOrThrow(src, "add", ".");
        Git.runOrThrow(src, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "--quiet", "-m", "init");
        ProjectRepo r = new ProjectRepo(new KitEnv(tmp.resolve("home"), "x"));
        Path dest = r.managedDir("acme/shop");
        assertTrue(dest.toString().replace('\\', '/').endsWith(".kit/projects/acme/shop"));
        Path got = r.cloneFrom(src.toString(), dest);
        assertTrue(Files.isRegularFile(got.resolve("README.md")));
        assertThrows(IllegalArgumentException.class, () -> r.cloneFrom(src.toString(), dest));
    }
}
