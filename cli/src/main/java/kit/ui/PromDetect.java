package kit.ui;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 이미 모니터링(Prometheus)이 있는 프로젝트를 찾아 AI 없이 바로 연결한다.
 * docker compose(프로젝트·monitoring·docker·infra 폴더)의 prometheus 서비스 포트, 또는 앱이 Prometheus 지표를 내보내면 기본 9090 을 본다.
 */
final class PromDetect {
    private PromDetect() {
    }

    private static final String[] DIRS = {"", "monitoring", "docker", "infra", "ops"};
    private static final String[] FILES = {"docker-compose.yml", "docker-compose.yaml", "compose.yml", "compose.yaml"};

    /** {url, source, up(지금 응답하는지)}. 단서가 없으면 null */
    static Map<String, Object> find(Path dir) {
        for (String d : DIRS) {
            for (String n : FILES) {
                Path f = d.isEmpty() ? dir.resolve(n) : dir.resolve(d).resolve(n);
                try {
                    if (!Files.isRegularFile(f) || Files.size(f) > 1_000_000) {
                        continue;
                    }
                    String t = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    if (!t.toLowerCase(Locale.ROOT).contains("prom/prometheus") && !t.toLowerCase(Locale.ROOT).contains("prometheus:")) {
                        continue;
                    }
                    Matcher m = Pattern.compile("[\"']?(?:127\\.0\\.0\\.1:|0\\.0\\.0\\.0:)?(\\d{2,5}):9090[\"']?").matcher(t);
                    String port = m.find() ? m.group(1) : "9090";
                    return result("http://localhost:" + port, dir.relativize(f).toString().replace('\\', '/'));
                } catch (IOException ignored) {
                    // 다음 파일
                }
            }
        }
        for (String b : new String[]{"build.gradle", "build.gradle.kts", "pom.xml"}) {
            try {
                Path f = dir.resolve(b);
                if (Files.isRegularFile(f) && new String(Files.readAllBytes(f), StandardCharsets.UTF_8).contains("micrometer-registry-prometheus")) {
                    Map<String, Object> r = result("http://localhost:9090", b);
                    return Boolean.TRUE.equals(r.get("up")) ? r : null;   // 앱 설정만 있고 Prometheus 가 안 떠 있으면 단서로 보지 않는다
                }
            } catch (IOException ignored) {
                // 다음 파일
            }
        }
        return null;
    }

    private static Map<String, Object> result(String url, String source) {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("url", url);
        r.put("source", source);
        r.put("up", up(url));
        return r;
    }

    static boolean up(String url) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url + "/-/ready").openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(2000);
            return c.getResponseCode() == 200;
        } catch (IOException e) {
            return false;
        }
    }

    /** compose 파일에서 Grafana 주소 (포트만 읽음, 접속 시험 안 함). 없으면 null */
    static String grafana(Path dir) {
        for (String d : DIRS) {
            for (String n : FILES) {
                Path f = d.isEmpty() ? dir.resolve(n) : dir.resolve(d).resolve(n);
                try {
                    if (!Files.isRegularFile(f) || Files.size(f) > 1_000_000) {
                        continue;
                    }
                    String t = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                    if (!t.contains("grafana/grafana")) {
                        continue;
                    }
                    Matcher m = Pattern.compile("[\"']?(?:127\\.0\\.0\\.1:|0\\.0\\.0\\.0:)?(\\d{2,5}):3000[\"']?").matcher(t);
                    return "http://localhost:" + (m.find() ? m.group(1) : "3000");
                } catch (IOException ignored) {
                    // 다음 파일
                }
            }
        }
        return null;
    }

    /**
     * 그 compose 파일의 Prometheus·Grafana 서비스만 켠다 (docker compose up -d <서비스>). 앱·DB 등 다른 서비스는 건드리지 않는다.
     * 사람이 화면에서 누를 때만 부른다. {ok, output}
     */
    static Map<String, Object> start(kit.core.KitEnv env, Path dir, String source) throws IOException, InterruptedException {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        Path f = dir.resolve(source).normalize();
        if (!f.startsWith(dir) || !Files.isRegularFile(f)) {
            r.put("ok", false);
            r.put("output", "compose 파일을 찾지 못했어요: " + source);
            return r;
        }
        java.util.List<String> cmd = new java.util.ArrayList<String>(java.util.Arrays.asList("docker", "compose", "-f", f.toString(), "up", "-d"));
        int svc = 0;
        for (Map<String, String> s : composeOf(f)) {
            String img = s.getOrDefault("image", "").toLowerCase(Locale.ROOT);
            if (img.contains("prometheus") || img.contains("grafana")) {
                cmd.add(s.get("_service"));
                svc++;
            }
        }
        if (svc == 0) {
            r.put("ok", false);
            r.put("output", source + "에 Prometheus 서비스가 없어요");
            return r;
        }
        return Containers.run(env, f, 300, cmd.subList(4, cmd.size()).toArray(new String[0]));
    }

    /** compose 파일 하나의 서비스 목록 (DbDetect.composeServices 는 폴더의 정해진 파일 이름만 읽어서, 같은 폴더를 넘긴다) */
    private static java.util.List<Map<String, String>> composeOf(Path f) {
        java.util.List<Map<String, String>> out = new java.util.ArrayList<Map<String, String>>();
        for (Map<String, String> s : kit.core.DbDetect.composeServices(f.getParent())) {
            if (f.getFileName().toString().equals(s.get("_file"))) {
                out.add(s);
            }
        }
        return out;
    }
}
