package kit.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 느린 쿼리 감시를 버튼 하나로 켜려고, 개발용 DB 접속 정보를 프로젝트 파일에서 찾는다.
 * docker compose 의 DB 서비스 환경 변수, 또는 Spring 설정에서 접속 주소가 이 PC(localhost)인 것만 본다 (운영 DB 는 건드리지 않음).
 * .env 같은 비밀값 파일은 읽지 않는다. 찾은 값은 화면·AI 로 보내지 않고 키트가 접속 정보 파일에만 쓴다.
 */
final class DbCreds {
    private DbCreds() {
    }

    /** {db, user, password, container, name, host, port, source}. 못 찾으면 null */
    static Map<String, String> find(Path dir) {
        Map<String, String> c = fromCompose(dir);
        return c != null ? c : fromSpring(dir);
    }

    static Map<String, String> fromCompose(Path dir) {
        for (Map<String, String> svc : kit.core.DbDetect.composeServices(dir)) {
            Map<String, String> b = new LinkedHashMap<String, String>();
            for (Map.Entry<String, String> e : svc.entrySet()) {
                b.put(e.getKey(), value(e.getValue()));
            }
            Map<String, String> r = fromService(b, svc.get("_file"));
            if (r != null) {
                return r;
            }
        }
        return null;
    }

    private static Map<String, String> fromService(Map<String, String> b, String source) {
        String image = b.getOrDefault("image", "").toLowerCase(Locale.ROOT);
        Map<String, String> r = new LinkedHashMap<String, String>();
        if (image.contains("mysql") || image.contains("mariadb")) {
            r.put("db", "mysql");
            String user = b.get("MYSQL_USER") != null ? b.get("MYSQL_USER") : b.get("MARIADB_USER");
            String pass = b.get("MYSQL_PASSWORD") != null ? b.get("MYSQL_PASSWORD") : b.get("MARIADB_PASSWORD");
            String root = b.get("MYSQL_ROOT_PASSWORD") != null ? b.get("MYSQL_ROOT_PASSWORD") : b.get("MARIADB_ROOT_PASSWORD");
            if (root != null) {   // 통계 테이블은 root 가 확실히 읽는다
                user = "root";
                pass = root;
            } else if ("yes".equalsIgnoreCase(b.get("MYSQL_ALLOW_EMPTY_PASSWORD"))) {
                user = "root";
                pass = "";
            }
            r.put("user", user);
            r.put("password", pass);
            r.put("name", b.get("MYSQL_DATABASE") != null ? b.get("MYSQL_DATABASE") : b.get("MARIADB_DATABASE"));
        } else if (image.contains("postgres")) {
            r.put("db", "postgres");
            r.put("user", b.getOrDefault("POSTGRES_USER", "postgres"));
            r.put("password", b.get("POSTGRES_PASSWORD"));
            r.put("name", b.get("POSTGRES_DB") != null ? b.get("POSTGRES_DB") : r.get("user"));
        } else {
            return null;
        }
        r.put("container", b.get("container_name"));
        r.put("source", source);
        return r.get("user") == null || r.get("password") == null || r.get("container") == null ? null : r;
    }

    private static final Pattern URL = Pattern.compile("jdbc:(mysql|mariadb|postgresql)://([^:/?]+)(?::(\\d+))?/([A-Za-z0-9_\\-]+)");

    static Map<String, String> fromSpring(Path dir) {
        Path res = dir.resolve("src/main/resources");
        if (!Files.isDirectory(res)) {
            return null;
        }
        List<Path> files = new ArrayList<Path>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(res, "application*.{yml,yaml,properties}")) {
            for (Path p : ds) {
                files.add(p);
            }
        } catch (IOException e) {
            return null;
        }
        files.sort((a, b) -> Integer.compare(rank(a), rank(b)));   // local·dev 프로필 먼저
        for (Path f : files) {
            try {
                String t = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                Matcher u = URL.matcher(t);
                if (!u.find()) {
                    continue;
                }
                String host = u.group(2);
                if (!host.equals("localhost") && !host.equals("127.0.0.1")) {
                    continue;   // 이 PC 의 DB 만
                }
                String user = prop(t, "username");
                String pass = prop(t, "password");
                if (user == null || pass == null) {
                    continue;
                }
                Map<String, String> r = new LinkedHashMap<String, String>();
                r.put("db", u.group(1).equals("postgresql") ? "postgres" : "mysql");
                r.put("user", user);
                r.put("password", pass);
                r.put("host", "127.0.0.1");
                r.put("port", u.group(3) != null ? u.group(3) : r.get("db").equals("postgres") ? "5432" : "3306");
                r.put("name", u.group(4));
                r.put("source", "src/main/resources/" + f.getFileName());
                return r;
            } catch (IOException ignored) {
                // 다음 파일
            }
        }
        return null;
    }

    private static int rank(Path p) {
        String n = p.getFileName().toString();
        return n.contains("local") ? 0 : n.contains("dev") ? 1 : n.matches("application\\.(yml|yaml|properties)") ? 2 : 3;
    }

    /** datasource 의 username/password (yml 의 "username: x" 또는 properties 의 "spring.datasource.username=x") */
    private static String prop(String text, String key) {
        Matcher m = Pattern.compile("(?m)^\\s*(?:spring\\.datasource\\.)?" + key + "\\s*[:=]\\s*(.*)$").matcher(text);
        return m.find() ? value(m.group(1)) : null;
    }

    /** 따옴표를 벗기고 ${VAR:기본값}·${VAR:-기본값} 은 기본값을 쓴다. 기본값 없는 변수면 null */
    static String value(String raw) {
        String v = raw.replaceAll("\\s+#.*$", "").trim().replaceAll("^[\"']|[\"']$", "");
        Matcher m = Pattern.compile("^\\$\\{[A-Za-z0-9_.]+:-?([^}]*)}$").matcher(v);
        if (m.matches()) {
            return m.group(1);
        }
        return v.contains("${") ? null : v;
    }
}
