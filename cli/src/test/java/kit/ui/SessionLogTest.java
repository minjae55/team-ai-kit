package kit.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionLogTest {

    @Test
    void 키트가_뒤에서_띄운_리뷰와_자동_분석은_사람의_대화로_세지_않는다() {
        assertTrue(SessionLog.byKit(SessionLog.clean("이번 푸시의 커밋들을 리뷰해 줘 (범위 abc..def).\n커밋:")));
        assertTrue(SessionLog.byKit(SessionLog.clean("(현재 시각: 2026-12-23 18:51:50 KST)\n\n아래 알림이 방금 왔다. incident-analysis 스킬로")));
        assertFalse(SessionLog.byKit(SessionLog.clean("이 커밋 리뷰해 줘")), "사람이 직접 한 리뷰 요청은 셈");
    }

    @Test
    void 대화가_이어지면_다시_읽고_그대로면_지난_요약을_쓴다(@TempDir Path tmp) throws Exception {
        Path f = Files.createDirectories(tmp.resolve("projects").resolve("p")).resolve("abcdefgh-1.jsonl");
        Files.write(f, (prompt("첫 요청", "2026-12-30T01:00:00Z") + "\n").getBytes(StandardCharsets.UTF_8));
        SessionLog.Session first = SessionLog.recent(tmp.resolve("projects"), 14).get(0);
        assertEquals(1, first.prompts);
        assertSame(first, SessionLog.recent(tmp.resolve("projects"), 14).get(0), "바뀌지 않은 파일은 다시 읽지 않음");

        Files.write(f, (prompt("두 번째 요청", "2026-12-30T01:05:00Z") + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        assertEquals(2, SessionLog.recent(tmp.resolve("projects"), 14).get(0).prompts);

        Files.delete(f);
        assertTrue(SessionLog.recent(tmp.resolve("projects"), 14).isEmpty(), "지운 기록은 보이지 않음");
    }

    private static String prompt(String text, String at) {
        return "{\"type\":\"user\",\"timestamp\":\"" + at + "\",\"cwd\":\"C:/p\",\"message\":{\"role\":\"user\",\"content\":\"" + text + "\"}}";
    }
}
