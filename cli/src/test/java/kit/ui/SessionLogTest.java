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

    @Test
    void 키트를_다시_켜도_바뀌지_않은_기록은_디스크_요약을_쓴다(@TempDir Path tmp) throws Exception {
        Path projects = tmp.resolve("projects");
        Path cache = tmp.resolve(".kit").resolve("cache").resolve("sessions.json");
        Path f = Files.createDirectories(projects.resolve("p")).resolve("abcdefgh-2.jsonl");
        byte[] real = (prompt("진짜 요청", "2026-12-30T01:00:00Z") + "\n").getBytes(StandardCharsets.UTF_8);
        Files.write(f, real);
        assertEquals(1, SessionLog.recent(projects, 14, cache).get(0).prompts);
        assertTrue(Files.isRegularFile(cache), "요약을 남김");

        // 크기·수정 시각은 그대로 두고 내용만 바꿔, 다시 켰을 때 파일을 읽지 않고 남긴 요약을 쓰는지 본다
        java.nio.file.attribute.FileTime mtime = Files.getLastModifiedTime(f);
        byte[] blank = new byte[real.length];
        java.util.Arrays.fill(blank, (byte) ' ');
        Files.write(f, blank);
        Files.setLastModifiedTime(f, mtime);
        SessionLog.forgetMemory();
        SessionLog.Session s = SessionLog.recent(projects, 14, cache).get(0);
        assertEquals(1, s.prompts);
        assertEquals("진짜 요청", s.firstPrompt);

        // 망가진 캐시는 버리고 기록을 다시 읽는다
        Files.write(f, real);
        Files.write(cache, "{broken".getBytes(StandardCharsets.UTF_8));
        SessionLog.forgetMemory();
        assertEquals(1, SessionLog.recent(projects, 14, cache).get(0).prompts);
        SessionLog.forgetMemory();
    }

    @Test
    void 여러_기록을_나눠_읽어도_빠짐없이_최근_순서로_보여_준다(@TempDir Path tmp) throws Exception {
        Path projects = tmp.resolve("projects");
        for (int i = 0; i < 12; i++) {
            Path f = Files.createDirectories(projects.resolve("p" + (i % 3))).resolve(String.format("s%07d-x.jsonl", i));
            StringBuilder lines = new StringBuilder();
            for (int k = 0; k <= i % 4; k++) {
                lines.append(prompt("요청 " + i + "-" + k, String.format("2026-12-%02dT01:0%d:00Z", 10 + i, k))).append('\n');
            }
            Files.write(f, lines.toString().getBytes(StandardCharsets.UTF_8));
        }
        java.util.List<SessionLog.Session> got = SessionLog.recent(projects, 14);
        assertEquals(12, got.size());
        for (int i = 0; i < 12; i++) {
            SessionLog.Session s = got.get(11 - i);
            assertEquals("요청 " + i + "-0", s.firstPrompt, "최근 것이 앞");
            assertEquals(i % 4 + 1, s.prompts);
        }
    }

    @Test
    void 스킬_eval_기록과_프로젝트_폴더_밖_파일은_세지_않는다(@TempDir Path tmp) throws Exception {
        Path projects = tmp.resolve("projects");
        byte[] one = (prompt("요청", "2026-12-30T01:00:00Z") + "\n").getBytes(StandardCharsets.UTF_8);
        Files.write(Files.createDirectories(projects.resolve("C--work-app")).resolve("aaaaaaaa-1.jsonl"), one);
        Files.write(Files.createDirectories(projects.resolve("C--tmp-kit-eval-abc")).resolve("bbbbbbbb-1.jsonl"), one);
        Files.write(projects.resolve("cccccccc-1.jsonl"), one);
        Files.write(projects.resolve("C--work-app").resolve("notes.txt"), one);
        Files.write(Files.createDirectories(projects.resolve("C--work-app").resolve("sub")).resolve("dddddddd-1.jsonl"), one);
        java.util.List<SessionLog.Session> got = SessionLog.recent(projects, 14);
        assertEquals(1, got.size());
        assertEquals("aaaaaaaa", got.get(0).id);
    }

    private static String prompt(String text, String at) {
        return "{\"type\":\"user\",\"timestamp\":\"" + at + "\",\"cwd\":\"C:/p\",\"message\":{\"role\":\"user\",\"content\":\"" + text + "\"}}";
    }
}
