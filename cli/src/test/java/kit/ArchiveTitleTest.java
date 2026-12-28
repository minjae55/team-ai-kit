package kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.FileSystemException;
import org.junit.jupiter.api.Test;

class ArchiveTitleTest {

    @Test
    void issue_title_has_request_and_ignores_skill_written_as_none() {
        assertEquals("", kit.command.ArchiveCommand.skillOrEmpty("없음"));
        assertEquals("", kit.command.ArchiveCommand.skillOrEmpty("(없음)"));
        assertEquals("code-review", kit.command.ArchiveCommand.skillOrEmpty(" code-review "));
        assertEquals("[오류 아카이브] code-review: 2차 코드 리뷰", kit.command.ArchiveCommand.issueTitle("code-review", "2차 코드 리뷰"));
        assertEquals("[오류 아카이브] 결제 승인 트랜잭션 분리", kit.command.ArchiveCommand.issueTitle("", "결제 승인 트랜잭션 분리"));
    }

    @Test
    void permission_denied_is_explained_not_reported_as_kit_bug() {
        Exception sandbox = new RuntimeException(new FileSystemException("/home/a/.kit/error-archive.jsonl", null, "Operation not permitted"));
        assertEquals("/home/a/.kit/error-archive.jsonl", Main.deniedPath(sandbox));
        assertNull(Main.deniedPath(new IllegalStateException("다른 오류")));
    }
}
