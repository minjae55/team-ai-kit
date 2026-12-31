package kit.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitReadCacheTest {

    @TempDir Path tmp;

    @Test
    void 태그가_늘면_캐시를_버리고_새_최신_태그를_보여_준다() throws IOException {
        Path repo = repoWithTag("v0.1.0");
        age(repo);
        assertEquals("v0.1.0", Git.latestTag(repo));
        assertEquals("v0.1.0", Git.latestTag(repo), "ref가 그대로면 같은 답");

        commit(repo, "b");
        Git.runOrThrow(repo, "tag", "v0.2.0");
        assertEquals("v0.2.0", Git.latestTag(repo));
        age(repo);
        assertEquals("v0.2.0", Git.latestTag(repo));
    }

    @Test
    void 원격_주소를_바꾸면_새_주소를_읽는다() throws IOException {
        Path repo = repoWithTag("v0.1.0");
        Git.runOrThrow(repo, "remote", "add", "origin", "https://example.com/a.git");
        age(repo);
        assertEquals("https://example.com/a.git", Git.originUrl(repo));
        Git.runOrThrow(repo, "remote", "set-url", "origin", "https://example.com/b.git");
        assertEquals("https://example.com/b.git", Git.originUrl(repo));
    }

    private Path repoWithTag(String tag) throws IOException {
        Path repo = Files.createDirectories(tmp.resolve("repo"));
        Git.runOrThrow(repo, "init", "--quiet", "-b", "main");
        Git.runOrThrow(repo, "config", "user.email", "test@example.com");
        Git.runOrThrow(repo, "config", "user.name", "test");
        commit(repo, "a");
        Git.runOrThrow(repo, "tag", tag);
        return repo;
    }

    private static void commit(Path repo, String name) throws IOException {
        Files.write(repo.resolve(name + ".txt"), name.getBytes(StandardCharsets.UTF_8));
        Git.runOrThrow(repo, "add", "-A");
        Git.runOrThrow(repo, "commit", "--quiet", "-m", name);
    }

    /** 캐시는 최근 2초 안에 바뀐 저장소에선 쓰지 않으므로, ref 파일 시각을 과거로 돌려 "조용한 저장소"를 만든다 */
    private static void age(Path repo) throws IOException {
        FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 60000);
        for (String f : new String[]{"HEAD", "packed-refs", "config", "refs/tags", "refs/heads", "refs/remotes/origin"}) {
            Path p = repo.resolve(".git").resolve(f);
            if (Files.exists(p)) {
                Files.setLastModifiedTime(p, old);
            }
        }
        assertTrue(Files.isDirectory(repo.resolve(".git")));
    }
}
