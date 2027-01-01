package kit.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 프로젝트 규칙 파일(AGENTS.md, 없으면 CLAUDE.md)의 규칙 한 줄 고치기·지우기와 전체 저장. 커밋은 사람이 한다 */
public final class ProjectRules {
    private ProjectRules() {
    }

    static Path file(Path dir) {
        return ProjectRoles.file(dir);
    }

    /** oldLine 과 똑같은 줄(앞뒤 공백 무시)을 newLine 으로 바꾼다. newLine 이 비면 지운다. 없으면 false */
    public static boolean edit(Path dir, String oldLine, String newLine) throws IOException {
        Path f = file(dir);
        if (!Files.isRegularFile(f) || oldLine == null || oldLine.trim().isEmpty()) {
            return false;
        }
        String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.split("\r?\n", -1);
        StringBuilder b = new StringBuilder();
        boolean done = false;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (!done && l.trim().equals(oldLine.trim())) {
                done = true;
                if (newLine == null || newLine.trim().isEmpty()) {
                    continue;
                }
                String indent = l.substring(0, l.indexOf(l.trim()));
                l = indent + newLine.trim().replace("\n", " ");
            }
            b.append(l);
            if (i < lines.length - 1) {
                b.append(nl);
            }
        }
        if (done) {
            Files.write(f, b.toString().getBytes(StandardCharsets.UTF_8));
        }
        return done;
    }

    /** 파일 전체를 바꾼다. 규칙 파일이 없으면 AGENTS.md 를 만든다.
     *  keepRoles: 화면의 규칙 편집기는 팀원 역할 표를 빼고 보내므로, 지금 파일의 역할 표를 그대로 붙인다 (팀원 탭에서 바꾼 것을 덮지 않게) */
    public static Path save(Path dir, String text, boolean keepRoles) throws IOException {
        Path f = file(dir);
        String t = text == null ? "" : text;
        if (keepRoles && Files.isRegularFile(f)) {
            t = ProjectRoles.write(t, ProjectRoles.read(new String(Files.readAllBytes(f), StandardCharsets.UTF_8)));
        }
        Files.write(f, t.getBytes(StandardCharsets.UTF_8));
        return f;
    }
}
