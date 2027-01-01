package kit.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** 프로젝트가 쓰는 DB 종류를 빌드 파일·docker compose 에서 찾는다 (설정값·비밀번호가 든 application 설정은 읽지 않는다) */
public final class DbDetect {
    private DbDetect() {
    }

    static final String[] FILES = {"build.gradle", "build.gradle.kts", "pom.xml", "package.json", "requirements.txt", "pyproject.toml",
        "docker-compose.yml", "docker-compose.yaml", "compose.yml", "compose.yaml"};

    /** "mysql", "postgres", 못 찾았거나 둘 다 있으면 null */
    public static String detect(Path project) {
        boolean pg = false;
        boolean my = false;
        for (String n : FILES) {
            Path f = project.resolve(n);
            try {
                if (!Files.isRegularFile(f) || Files.size(f) > 1_000_000) {
                    continue;
                }
                String t = new String(Files.readAllBytes(f), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                pg |= t.contains("postgresql") || t.contains("postgres:") || t.contains("image: postgres") || t.contains("\"pg\"") || t.contains("psycopg");
                my |= t.contains("mysql") || t.contains("mariadb");
            } catch (IOException ignored) {
                // 못 읽는 파일은 건너뛴다
            }
        }
        return pg == my ? null : pg ? "postgres" : "mysql";
    }

    /** docker compose 의 서비스마다 image·container_name·environment 값 ("services:" 바로 아래 키가 서비스) */
    public static java.util.List<java.util.Map<String, String>> composeServices(Path project) {
        java.util.List<java.util.Map<String, String>> out = new java.util.ArrayList<java.util.Map<String, String>>();
        for (String n : new String[]{"docker-compose.yml", "docker-compose.yaml", "compose.yml", "compose.yaml"}) {
            Path f = project.resolve(n);
            try {
                if (!Files.isRegularFile(f) || Files.size(f) > 1_000_000) {
                    continue;
                }
                boolean inServices = false;
                int svcIndent = -1;
                java.util.Map<String, String> cur = null;
                for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("#")) {
                        continue;
                    }
                    int in = line.length() - line.replaceAll("^\\s+", "").length();
                    if (in == 0) {
                        inServices = t.equals("services:");
                        svcIndent = -1;
                        cur = null;
                        continue;
                    }
                    if (!inServices) {
                        continue;
                    }
                    if (svcIndent < 0) {
                        svcIndent = in;
                    }
                    if (in == svcIndent && t.matches("[A-Za-z0-9_.-]+:")) {
                        cur = new java.util.LinkedHashMap<String, String>();
                        cur.put("_service", t.substring(0, t.length() - 1));
                        cur.put("_file", n);
                        out.add(cur);
                        continue;
                    }
                    java.util.regex.Matcher kv = java.util.regex.Pattern.compile("^-?\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*[:=]\\s*(.*)$").matcher(t);
                    if (cur != null && kv.matches() && !kv.group(2).isEmpty()) {
                        cur.putIfAbsent(kv.group(1), kv.group(2).replaceAll("\\s+#.*$", "").trim().replaceAll("^[\"']|[\"']$", ""));
                    }
                }
            } catch (IOException ignored) {
                // 못 읽는 파일은 건너뛴다
            }
            if (!out.isEmpty()) {
                break;
            }
        }
        return out;
    }

    /** docker compose 에서 DB 서비스(mysql·mariadb·postgres 이미지)의 container_name. 없거나 못 찾으면 null */
    public static String container(Path project) {
        for (java.util.Map<String, String> svc : composeServices(project)) {
            if (db(svc.get("image")) && svc.get("container_name") != null) {
                return svc.get("container_name");
            }
        }
        return null;
    }

    private static boolean db(String image) {
        String i = image == null ? "" : image.toLowerCase(Locale.ROOT);
        return i.contains("mysql") || i.contains("mariadb") || i.contains("postgres");
    }

    /** INCIDENT_DB_TYPE 값을 mysql/postgres 로 맞춘다. 모르는 값은 null */
    public static String normalize(String v) {
        if (v == null) {
            return null;
        }
        String s = v.trim().toLowerCase(Locale.ROOT);
        return s.equals("mysql") || s.equals("mariadb") ? "mysql" : s.equals("postgres") || s.equals("postgresql") || s.equals("pg") ? "postgres" : null;
    }
}
