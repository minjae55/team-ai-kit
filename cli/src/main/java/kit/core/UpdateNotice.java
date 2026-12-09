package kit.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Codex·Gemini·Antigravity용 업데이트 알림. 이 도구들은 세션을 열 때 키트 명령을 실행하지 못해서(Claude Code 훅 같은 것),
 * 세션마다 읽는 지침 파일의 키트 관리 구역 끝에 알림을 하루 동안 붙인다. 하루가 지나면 다음 업데이트 확인(6시간마다) 때 빠진다.
 * Claude Code는 세션 시작 훅이 같은 알림을 대신 띄우므로 여기서 다루지 않는다.
 */
public final class UpdateNotice {
    static final String FILE = "update-notice-tools.txt";
    static final Duration KEEP = Duration.ofHours(24);

    private UpdateNotice() {}

    /** 알림을 하루 동안 남긴다. notes 는 CHANGELOG 의 새 줄 (앞의 두 줄만 쓴다) */
    public static void save(KitEnv env, String line, List<String> notes) throws IOException {
        StringBuilder b = new StringBuilder(Instant.now().plus(KEEP).toString()).append('\n').append(line).append('\n');
        for (int i = 0; i < Math.min(2, notes.size()); i++) {
            b.append("- ").append(notes.get(i).replaceFirst("^-\\s*", "")).append('\n');
        }
        Files.createDirectories(env.kitDir());
        Files.write(env.kitDir().resolve(FILE), b.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 공통 지식 본문 끝에 아직 유효한 알림을 붙인다. 기한이 지났으면 알림 파일을 지우고 본문만 돌려준다 */
    public static String decorate(KitEnv env, String body) {
        Path f = env.kitDir().resolve(FILE);
        try {
            if (!Files.exists(f)) {
                return body;
            }
            String[] lines = new String(Files.readAllBytes(f), StandardCharsets.UTF_8).split("\n");
            Instant until = Instant.parse(lines[0].trim());
            if (lines.length < 2 || until.isBefore(Instant.now())) {
                Files.deleteIfExists(f);
                return body;
            }
            String when = DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(ZoneId.systemDefault()).format(until);
            StringBuilder b = new StringBuilder(body).append("\n\n## 키트 업데이트 알림 (").append(when).append("까지)\n");
            for (int i = 1; i < lines.length; i++) {
                b.append(lines[i]).append('\n');
            }
            b.append("이 대화의 첫 답변 맨 앞에 \"팀 AI 키트가 vX → vY로 업데이트됐어요: (바뀐 것 한 줄)\"이라고 한 번만 알린다. 사람이 묻지 않으면 다시 말하지 않는다");
            return b.toString();
        } catch (IOException | RuntimeException e) {
            return body;   // 알림 파일이 깨졌으면 알림 없이
        }
    }
}
