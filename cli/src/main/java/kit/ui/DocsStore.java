package kit.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 프로젝트 문서(회의록·요구사항·DB 설계·기타): 프로젝트의 docs/&lt;종류&gt;/*.md 를 읽고 쓴다.
 * git으로 팀과 공유되고 AI 도구도 그대로 읽도록 저장소 안의 마크다운으로 둔다. 커밋은 하지 않는다.
 */
public final class DocsStore {

    public static final List<String> KINDS = Collections.unmodifiableList(Arrays.asList("meetings", "requirements", "db", "etc"));
    private static final Pattern REL = Pattern.compile("(meetings|requirements|db|etc)/[^/\\\\]+\\.md");
    private static final int MAX_BYTES = 1024 * 1024;
    private static final String MEDIA_EXT = "png|jpe?g|gif|webp|mp4|webm|mov";
    private static final Pattern ASSET = Pattern.compile("assets/[^/\\\\]+\\.(" + MEDIA_EXT + ")", Pattern.CASE_INSENSITIVE);
    /** git 저장소에 함께 올라가므로 GitHub 경고선(50MB) 아래로 막는다 */
    public static final long MAX_ASSET = 50L * 1024 * 1024;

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
                    m.put("icon", nz(fm.get("icon"), ""));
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

    private static final Pattern FLYWAY = Pattern.compile("[Vv](\\d+)(?:[._]\\d+)*__.+\\.sql");
    private static final java.util.Set<String> SKIP = new java.util.HashSet<String>(java.util.Arrays.asList(
            ".git", "node_modules", "build", "target", "out", "dist", ".gradle", ".idea", "bin", ".claude", "docs"));

    /** 마이그레이션을 둘 곳: 프로젝트의 Flyway 폴더(…/db/migration, src/main/resources 아래 우선), 없으면 docs/db/migrations */
    Path migrationDir() throws IOException {
        Path project = docs.getParent();
        List<Path> found = new ArrayList<Path>();
        findMigration(project, 0, found);
        for (Path p : found) {
            if (p.toString().replace('\\', '/').contains("src/main/resources/")) {
                return p;
            }
        }
        return found.isEmpty() ? docs.resolve("db").resolve("migrations") : found.get(0);
    }

    private static void findMigration(Path dir, int depth, List<Path> found) throws IOException {
        if (depth > 7 || found.size() > 5) {
            return;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) || SKIP.contains(n)) {
                    continue;
                }
                if ("migration".equals(n) && "db".equals(String.valueOf(p.getParent().getFileName()))) {
                    found.add(p);
                } else {
                    findMigration(p, depth + 1, found);
                }
            }
        } catch (java.nio.file.AccessDeniedException ignored) {
            // 읽을 수 없는 폴더는 건너뛴다
        }
    }

    /** 다음 마이그레이션 파일 이름과 위치 (저장 전에 화면에 보여 준다) */
    public Map<String, Object> migrationInfo(String desc) throws IOException {
        Path dir = migrationDir();
        int max = 0;
        if (Files.isDirectory(dir)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path p : ds) {
                    Matcher m = FLYWAY.matcher(p.getFileName().toString());
                    if (m.matches()) {
                        max = Math.max(max, Integer.parseInt(m.group(1)));
                    }
                }
            }
        }
        String d = desc == null ? "" : desc.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (d.length() > 50) {
            d = d.substring(0, 50).replaceAll("_+$", "");
        }
        String name = "V" + (max + 1) + "__" + (d.isEmpty() ? "schema_change" : d) + ".sql";
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("dir", docs.getParent().relativize(dir).toString().replace('\\', '/'));
        m.put("name", name);
        m.put("flyway", !dir.startsWith(docs));
        return m;
    }

    /** 설계 차이로 만든 ALTER SQL 을 다음 버전 마이그레이션 파일로 새로 만든다 (있는 파일은 덮어쓰지 않음, DB에는 실행하지 않음) */
    public Map<String, Object> saveMigration(String desc, String text) throws IOException {
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("마이그레이션 SQL이 비었거나 너무 커요");
        }
        Map<String, Object> info = migrationInfo(desc);
        Path dir = docs.getParent().resolve((String) info.get("dir")).normalize();
        if (!dir.startsWith(docs.getParent())) {
            throw new IllegalArgumentException("프로젝트 밖에는 저장하지 않아요");
        }
        Files.createDirectories(dir);
        Path out = dir.resolve((String) info.get("name"));
        Files.write(out, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        info.put("path", info.get("dir") + "/" + info.get("name"));
        return info;
    }

    /** DB 설계 문서에서 만든 CREATE TABLE 을 문서 옆 &lt;이름&gt;.&lt;문법&gt;.sql 로 저장한다 (같은 이름이면 덮어씀) */
    public Map<String, Object> saveSql(String rel, String dialect, String text) throws IOException {
        Path md = resolve(rel);
        if (!rel.startsWith("db/") || !Files.isRegularFile(md, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("DB 설계 문서를 먼저 저장해 주세요");
        }
        if (dialect == null || !dialect.matches("mysql|postgresql")) {
            throw new IllegalArgumentException("SQL 문법은 mysql 또는 postgresql 이에요");
        }
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("SQL이 너무 커요 (1MB 이하)");
        }
        String name = md.getFileName().toString();
        String out = name.substring(0, name.length() - 3) + "." + dialect + ".sql";
        Files.write(md.resolveSibling(out), bytes);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("path", "db/" + out);
        return m;
    }

    /** 본문에 넣을 이미지·영상을 docs/assets/ 에 저장한다. 이름은 시각-원래이름이라 겹치지 않는다 */
    public Map<String, Object> saveAsset(String name, InputStream in) throws IOException {
        String n = name == null ? "" : name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        int dot = n.lastIndexOf('.');
        String ext = dot < 0 ? "" : n.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!ext.matches(MEDIA_EXT)) {
            throw new IllegalArgumentException("이미지(png·jpg·gif·webp)와 영상(mp4·webm·mov)만 넣을 수 있어요");
        }
        String stem = slug(dot < 0 ? n : n.substring(0, dot));
        String base = "assets/" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + (stem.isEmpty() ? "file" : stem);
        String rel = base + "." + ext;
        for (int i = 2; Files.exists(assetPath(rel), LinkOption.NOFOLLOW_LINKS); i++) {
            rel = base + "-" + i + "." + ext;
        }
        Path f = assetPath(rel);
        Files.createDirectories(f.getParent());
        Path tmp = Files.createTempFile(f.getParent(), ".upload-", ".part");
        long total = 0;
        try {
            byte[] buf = new byte[65536];
            try (OutputStream out = Files.newOutputStream(tmp)) {
                for (int r; (r = in.read(buf)) > 0; ) {
                    total += r;
                    if (total > MAX_ASSET) {
                        throw new IllegalArgumentException("파일이 너무 커요 (50MB 이하). 큰 영상은 링크로 걸어 주세요");
                    }
                    out.write(buf, 0, r);
                }
            }
            if (total == 0) {
                throw new IllegalArgumentException("빈 파일이에요");
            }
            Files.move(tmp, f);
        } finally {
            Files.deleteIfExists(tmp);
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("path", rel);
        m.put("size", total);
        return m;
    }

    /** 저장된 첨부 파일. docs/assets/ 바로 아래의 이미지·영상만 준다 */
    public Path asset(String rel) throws IOException {
        Path f = assetPath(rel);
        if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("첨부 파일을 찾지 못했어요: " + rel);
        }
        return f;
    }

    static String mime(Path f) {
        String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
        String ext = n.substring(n.lastIndexOf('.') + 1);
        switch (ext) {
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "mp4": return "video/mp4";
            case "webm": return "video/webm";
            case "mov": return "video/quicktime";
            default: return "application/octet-stream";
        }
    }

    private Path assetPath(String rel) throws IOException {
        if (rel == null || !ASSET.matcher(rel).matches() || rel.contains("..")) {
            throw new IllegalArgumentException("첨부 경로가 올바르지 않아요: " + rel);
        }
        Path f = docs.resolve(rel).normalize();
        if (!f.startsWith(docs) || Files.isSymbolicLink(docs) || Files.isSymbolicLink(f.getParent())) {
            throw new IllegalArgumentException("첨부 경로가 올바르지 않아요: " + rel);
        }
        return f;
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
