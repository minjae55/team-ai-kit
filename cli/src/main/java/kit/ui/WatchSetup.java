package kit.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kit.core.AlertWatch;
import kit.core.KitEnv;
import kit.core.SlowQueryPoller;

/**
 * 느린 쿼리 감시를 한 번에 설정한다: 접속 정보 파일(~/.kit/db/&lt;프로젝트&gt;.cnf, 나만 읽기)을 키트가 직접 쓰고,
 * AGENTS.md 에 INCIDENT_DB_* 줄을 넣고, 감시가 읽는 통계 테이블을 한 번 읽어 접속을 시험한다.
 * 비밀번호는 이 파일에만 남고 AI 대화·화면·로그로 나가지 않는다.
 */
final class WatchSetup {
    private WatchSetup() {
    }

    static final String HEAD = "## 느린 쿼리 감시";

    static Path cnfPath(KitEnv env, Path dir) {
        return env.kitDir().resolve("db").resolve(dir.getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "_") + ".cnf");
    }

    static String shownPath(Path cnf) {
        Path home = java.nio.file.Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize();
        Path c = cnf.toAbsolutePath().normalize();
        return c.startsWith(home) ? "~/" + home.relativize(c).toString().replace('\\', '/') : c.toString();
    }

    /** MySQL 클라이언트(--defaults-extra-file)도 읽을 수 있게 [client] 절로 쓴다. db_query.sh 는 user=·password= 줄만 본다 */
    static void writeCnf(Path f, String user, String password) throws IOException {
        Files.createDirectories(f.getParent());
        ownerOnly(f.getParent(), true);
        String body = "[client]\nuser=" + user.trim() + "\npassword=" + (password == null ? "" : password) + "\n";
        Files.write(f, body.getBytes(StandardCharsets.UTF_8));
        ownerOnly(f, false);
    }

    private static void ownerOnly(Path p, boolean dir) {
        try {
            Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString(dir ? "rwx------" : "rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows 는 사용자 폴더 권한을 그대로 쓴다
        }
    }

    /** 이미 있는 INCIDENT_DB_X= 값은 그 자리에서 바꾸고, 없는 키는 "## 느린 쿼리 감시" 절에 붙인다. 값이 비면 그 키는 건드리지 않는다 */
    static String withSettings(String text, Map<String, String> kv) {
        String t = text == null ? "" : text;
        StringBuilder add = new StringBuilder();
        for (Map.Entry<String, String> e : kv.entrySet()) {
            if (e.getValue() == null || e.getValue().trim().isEmpty()) {
                continue;
            }
            String v = e.getValue().trim().replaceAll("[\\s`#]", "");
            Matcher m = Pattern.compile("(" + e.getKey() + "=)[^\\s`#]*").matcher(t);
            if (m.find()) {
                t = t.substring(0, m.start()) + m.group(1) + v + t.substring(m.end());
            } else {
                add.append("- `").append(e.getKey()).append('=').append(v).append("`\n");
            }
        }
        if (add.length() == 0) {
            return t;
        }
        Matcher sec = Pattern.compile("(?m)^" + Pattern.quote(HEAD) + "[^\\n]*\\n[\\s\\S]*?(?=^##\\s|\\z)").matcher(t);
        if (sec.find()) {
            String block = sec.group().replaceAll("\\s+$", "") + "\n" + add + "\n";
            return t.substring(0, sec.start()) + block + t.substring(sec.end());
        }
        return t.replaceAll("\\s+$", "") + (t.trim().isEmpty() ? "" : "\n\n") + HEAD + "\n\n" + add;
    }

    /** 감시가 읽는 통계를 한 번 읽어 본다. {ok, reason(auth|perm|ext|conn|client|other), output} */
    static Map<String, Object> test(KitEnv env, Path dir) throws IOException, InterruptedException {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        Path watch = SlowQueryPoller.findScript(env);
        Path script = watch == null ? null : watch.resolveSibling("db_query.sh");
        if (script == null || !Files.isRegularFile(script)) {
            r.put("ok", false);
            r.put("reason", "other");
            r.put("output", "장애 분석 스킬의 db_query.sh를 찾지 못했어요. kit sync로 스킬을 받아 주세요");
            return r;
        }
        Map<String, String> pe = AlertWatch.projectEnv(dir);
        String sql = "postgres".equals(pe.get("INCIDENT_DB_TYPE"))
                ? "SELECT count(*) FROM pg_stat_statements"
                : "SELECT COUNT(*) FROM performance_schema.events_statements_summary_by_digest";
        ProcessBuilder pb = new ProcessBuilder("bash", script.toString(), sql).directory(dir.toFile()).redirectErrorStream(true);
        pb.environment().putAll(pe);
        pb.environment().put("PATH", AlertWatch.withToolPaths(pb.environment().get("PATH"), env.home()));
        Process p = pb.start();
        p.getOutputStream().close();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0 && buf.size() < 20000) {
                    buf.write(b, 0, n);
                }
            } catch (IOException ignored) {
                // 끝
            }
        });
        reader.start();
        boolean done = p.waitFor(25, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
        }
        reader.join(2000);
        String out = new String(buf.toByteArray(), StandardCharsets.UTF_8).trim();
        boolean ok = done && p.exitValue() == 0;
        r.put("ok", ok);
        r.put("reason", ok ? "" : !done ? "conn" : reason(out));
        r.put("output", out.length() > 600 ? out.substring(0, 600) + "…" : out);
        return r;
    }

    static String reason(String out) {
        String o = out.toLowerCase(java.util.Locale.ROOT);
        if (o.contains("access denied for user") || o.contains("password authentication failed") || o.contains("authentication failed")) {
            return "auth";
        }
        if (o.contains("pg_stat_statements") && (o.contains("does not exist") || o.contains("must be loaded"))) {
            return "ext";
        }
        if (o.contains("command denied") || o.contains("permission denied")) {
            return "perm";
        }
        if (o.contains("클라이언트도")) {
            return "client";
        }
        if (o.contains("no such container") || o.contains("can't connect") || o.contains("could not connect") || o.contains("connection refused")
                || o.contains("is not running") || o.contains("unknown mysql server host") || o.contains("could not translate host")) {
            return "conn";
        }
        return "other";
    }
}
