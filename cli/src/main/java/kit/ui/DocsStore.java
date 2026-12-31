package kit.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 프로젝트 문서(회의록·요구사항·DB 설계·기타): 프로젝트의 docs/&lt;종류&gt;/*.md 를 읽고 쓴다.
 * git으로 팀과 공유되고 AI 도구도 그대로 읽도록 저장소 안의 마크다운으로 둔다. 커밋은 하지 않는다.
 */
public final class DocsStore {

    public static final List<String> KINDS = Collections.unmodifiableList(Arrays.asList("meetings", "requirements", "db", "etc"));
    private static final Pattern REL = Pattern.compile("(meetings|requirements|db|etc)/[^/\\\\]+\\.md");
    private static final int MAX_BYTES = 1024 * 1024;

    private final Path docs;

    public DocsStore(Path project) {
        this.docs = project.toAbsolutePath().normalize().resolve("docs");
    }

    /** 종류별 문서 목록. 제목·상태·날짜는 파일 맨 위 속성(--- 사이)에서 읽고, 없으면 파일 이름을 제목으로 쓴다 */
    public List<Map<String, Object>> list() throws IOException {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (String kind : KINDS) {
            Path dir = docs.resolve(kind);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.md")) {
                for (Path f : ds) {
                    if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    Map<String, String> fm = frontMatter(head(f));
                    String name = f.getFileName().toString();
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("kind", kind);
                    m.put("path", kind + "/" + name);
                    m.put("title", nz(fm.get("title"), name.substring(0, name.length() - 3)));
                    m.put("status", nz(fm.get("status"), ""));
                    m.put("date", nz(fm.get("date"), ""));
                    m.put("version", nz(fm.get("version"), ""));
                    m.put("modified", Files.getLastModifiedTime(f).toMillis());
                    out.add(m);
                }
            }
        }
        Collections.sort(out, (a, b) -> Long.compare((Long) b.get("modified"), (Long) a.get("modified")));
        return out;
    }

    public Map<String, Object> read(String rel) throws IOException {
        Path f = resolve(rel);
        if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("문서를 찾지 못했어요: " + rel);
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("path", rel);
        m.put("text", new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
        m.put("modified", Files.getLastModifiedTime(f).toMillis());
        return m;
    }

    /**
     * rel 이 비었으면 새 문서를 만든다 (회의록은 날짜-제목.md, 같은 이름이 있으면 -2, -3…).
     * 있는 문서는 base(읽었을 때의 수정 시각)가 지금과 다르면 저장하지 않는다: git pull 이나 다른 사람이 먼저 바꾼 내용을 덮지 않게.
     */
    public Map<String, Object> save(String rel, String kind, String title, String text, long base) throws IOException {
        if (text == null) {
            text = "";
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("문서가 너무 커요 (1MB 이하)");
        }
        Path f;
        if (rel == null || rel.trim().isEmpty()) {
            if (!KINDS.contains(kind)) {
                throw new IllegalArgumentException("없는 문서 종류예요: " + kind);
            }
            String slug = slug(title);
            String stem = "meetings".equals(kind) ? LocalDate.now() + (slug.isEmpty() ? "" : "-" + slug) : (slug.isEmpty() ? "문서" : slug);
            rel = kind + "/" + stem + ".md";
            for (int i = 2; Files.exists(resolve(rel), LinkOption.NOFOLLOW_LINKS); i++) {
                rel = kind + "/" + stem + "-" + i + ".md";
            }
            f = resolve(rel);
            Files.createDirectories(f.getParent());
            Files.write(f, bytes, StandardOpenOption.CREATE_NEW);
        } else {
            f = resolve(rel);
            if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("문서를 찾지 못했어요: " + rel);
            }
            if (Files.getLastModifiedTime(f).toMillis() != base) {
                throw new IllegalStateException("다른 곳에서 먼저 바뀐 문서예요. 다시 열어 바뀐 내용을 확인한 뒤 저장해 주세요");
            }
            Files.write(f, bytes, StandardOpenOption.TRUNCATE_EXISTING);
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("path", rel);
        m.put("modified", Files.getLastModifiedTime(f).toMillis());
        return m;
    }

    /** docs/&lt;종류&gt;/&lt;이름&gt;.md 만 허용한다. 하위 폴더·.. ·다른 확장자·링크로 docs 밖을 가리키는 경로는 막는다 */
    Path resolve(String rel) throws IOException {
        if (rel == null || !REL.matcher(rel).matches() || rel.contains("..")) {
            throw new IllegalArgumentException("문서 경로가 올바르지 않아요: " + rel);
        }
        Path f = docs.resolve(rel).normalize();
        if (!f.startsWith(docs)) {
            throw new IllegalArgumentException("문서 경로가 올바르지 않아요: " + rel);
        }
        for (Path p : Arrays.asList(docs, f.getParent())) {
            if (Files.isSymbolicLink(p)) {
                throw new IllegalArgumentException("링크로 된 폴더에는 저장하지 않아요: " + p.getFileName());
            }
        }
        return f;
    }

    static String slug(String title) {
        String s = title == null ? "" : title.trim().replaceAll("[\\\\/:*?\"<>|#%&{}$!'@`=+\\[\\]]", "").replaceAll("\\s+", "-").replaceAll("-{2,}", "-");
        s = s.replaceAll("^[-.]+|[-.]+$", "");
        return s.length() > 60 ? s.substring(0, 60) : s;
    }

    /** 맨 위 --- 사이의 "키: 값" 줄 */
    static Map<String, String> frontMatter(String text) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        String[] lines = text.split("\r?\n");
        if (lines.length == 0 || !lines[0].trim().equals("---")) {
            return m;
        }
        for (int i = 1; i < lines.length && !lines[i].trim().equals("---"); i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) {
                m.put(lines[i].substring(0, c).trim(), lines[i].substring(c + 1).trim());
            }
        }
        return m;
    }

    private static String head(Path f) throws IOException {
        byte[] all = Files.readAllBytes(f);
        return new String(all, 0, Math.min(all.length, 8192), StandardCharsets.UTF_8);
    }

    private static String nz(String v, String fallback) {
        return v == null || v.isEmpty() ? fallback : v;
    }
}
