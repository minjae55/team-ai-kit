package kit.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 프로젝트 AGENTS.md 의 "## 담당" 표 (kit init --team 이 만든 형식)로 파일의 담당자를 찾는다.
 * <pre>
 * ## 담당
 * 기능 폴더: `src/main/java/com/acme/shop/domain/`
 * | 경로 | 내용 | 담당 |
 * |---|---|---|
 * | `order/` | 주문 | 민수 |
 * | `frontend/` | 화면 | 지은 |
 * </pre>
 * 경로는 "기능 폴더 + 경로" 또는 저장소 기준 경로로 맞춘다. (이름)·(확인 필요)처럼 안 채운 칸은 담당자 없음으로 본다.
 */
public final class Owners {

    static final Pattern ROW = Pattern.compile("^\\|\\s*`?([^`|]+?)`?\\s*\\|[^|]*\\|\\s*([^|]*?)\\s*\\|\\s*$");
    static final Pattern BASE = Pattern.compile("기능 폴더:\\s*`([^`]+)`");

    static final class Entry {
        final String path;
        final String owner;
        Entry(String path, String owner) { this.path = path; this.owner = owner; }
    }

    private final List<Entry> entries = new ArrayList<Entry>();

    private Owners() {}

    /** 저장소의 AGENTS.md(없으면 CLAUDE.md)를 읽는다. 표가 없으면 빈 목록 */
    public static Owners read(Path repo) {
        Owners o = new Owners();
        for (String name : new String[]{"AGENTS.md", "CLAUDE.md"}) {
            Path f = repo.resolve(name);
            if (Files.isRegularFile(f)) {
                try {
                    o.parse(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                    // 못 읽으면 담당자 없음
                }
                if (!o.entries.isEmpty()) {
                    break;
                }
            }
        }
        return o;
    }

    /** AGENTS.md 글에서 바로 (시험용) */
    public static Owners fromText(String md) {
        Owners o = new Owners();
        o.parse(md);
        return o;
    }

    private void parse(String md) {
        boolean in = false;
        String base = "";
        for (String raw : md.split("\\R")) {
            String l = raw.trim();
            if (l.startsWith("#")) {
                in = l.matches("^#{1,4}\\s*담당.*");
                continue;
            }
            if (!in) {
                continue;
            }
            Matcher b = BASE.matcher(l);
            if (b.find()) {
                base = b.group(1).replace('\\', '/');
                if (!base.endsWith("/")) {
                    base += "/";
                }
                continue;
            }
            Matcher m = ROW.matcher(l);
            if (!m.matches()) {
                continue;
            }
            String path = m.group(1).trim().replace('\\', '/');
            String owner = m.group(2).trim();
            if (path.equals("경로") || path.startsWith("-") || path.startsWith("(") || owner.isEmpty() || owner.startsWith("(") || owner.startsWith("-")) {
                continue;   // 머리줄·구분줄·안 채운 칸
            }
            entries.add(new Entry(path, owner));
            if (!base.isEmpty() && !path.startsWith(base)) {
                entries.add(new Entry(base + path, owner));
            }
        }
    }

    /** 파일(저장소 기준 경로)의 담당자. 가장 길게 맞는 경로의 담당자, 없으면 null */
    public String of(String file) {
        String f = file.replace('\\', '/');
        Entry best = null;
        for (Entry e : entries) {
            String p = e.path.endsWith("/") ? e.path : e.path + (e.path.contains(".") ? "" : "/");
            boolean hit = f.equals(e.path) || f.startsWith(p);
            if (hit && (best == null || e.path.length() > best.path.length())) {
                best = e;
            }
        }
        return best == null ? null : best.owner;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }
}
