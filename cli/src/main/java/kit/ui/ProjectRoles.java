package kit.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 프로젝트 팀원의 역할. 프로젝트 AGENTS.md(없으면 CLAUDE.md)의 "## 팀원 역할" 표에 둔다.
 * 저장소에 들어가니 커밋하면 팀원 모두와 AI가 같은 표를 본다.
 */
public final class ProjectRoles {
    static final String HEAD = "## 팀원 역할";
    private static final Pattern SECTION = Pattern.compile("(?m)^##\\s*팀원 역할[^\\n]*\\n[\\s\\S]*?(?=^##\\s|\\z)");

    private ProjectRoles() {
    }

    static Path file(Path dir) {
        if (Files.isRegularFile(dir.resolve("AGENTS.md")) || !Files.isRegularFile(dir.resolve("CLAUDE.md"))) {
            return dir.resolve("AGENTS.md");
        }
        return dir.resolve("CLAUDE.md");
    }

    /** 표의 줄마다 {name, role, area} */
    public static List<Map<String, String>> read(String text) {
        List<Map<String, String>> out = new ArrayList<Map<String, String>>();
        Matcher m = SECTION.matcher(text == null ? "" : text);
        if (!m.find()) {
            return out;
        }
        for (String line : m.group().split("\n")) {
            String t = line.trim();
            if (!t.startsWith("|") || t.matches("^\\|[\\s:|-]+\\|?$")) {
                continue;
            }
            String[] c = t.replaceAll("^\\||\\|$", "").split("\\|", -1);
            String name = c.length > 0 ? c[0].trim() : "";
            if (name.isEmpty() || name.equals("팀원")) {
                continue;
            }
            Map<String, String> r = new LinkedHashMap<String, String>();
            r.put("name", name);
            r.put("role", c.length > 1 ? c[1].trim() : "");
            r.put("area", c.length > 2 ? c[2].trim() : "");
            out.add(r);
        }
        return out;
    }

    /** 표를 새로 쓴다. 역할과 맡은 일이 모두 빈 팀원은 뺀다. 표가 비면 절을 지운다 */
    public static String write(String text, List<Map<String, String>> roles) {
        StringBuilder b = new StringBuilder();
        for (Map<String, String> r : roles) {
            String name = cell(r.get("name")), role = cell(r.get("role")), area = cell(r.get("area"));
            // 이름만 적고 비워 둔 줄은 남기지 않는다. GitHub로 초대한 @아이디는 실제 팀원이라 비어 있어도 남긴다
            if (!name.isEmpty() && (name.startsWith("@") || !(role.isEmpty() && area.isEmpty()))) {
                b.append("| ").append(name).append(" | ").append(role).append(" | ").append(area).append(" |\n");
            }
        }
        String section = b.length() == 0 ? "" : HEAD + "\n\n| 팀원 | 역할 | 맡은 일 |\n|---|---|---|\n" + b + "\n";
        String src = text == null ? "" : text;
        Matcher m = SECTION.matcher(src);
        if (m.find()) {
            return src.substring(0, m.start()) + section + src.substring(m.end());
        }
        if (section.isEmpty()) {
            return src;
        }
        return src.isEmpty() ? section : src.replaceAll("\\s*$", "") + "\n\n" + section;
    }

    private static String cell(String s) {
        return s == null ? "" : s.replace("|", "/").replaceAll("\\s+", " ").trim();
    }

    public static Path save(Path dir, List<Map<String, String>> roles) throws IOException {
        Path f = file(dir);
        String old = Files.isRegularFile(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "";
        Files.write(f, write(old, roles).getBytes(StandardCharsets.UTF_8));
        return f;
    }
}
