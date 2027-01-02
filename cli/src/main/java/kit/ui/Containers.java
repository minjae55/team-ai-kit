package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import kit.core.AlertWatch;
import kit.core.DbDetect;
import kit.core.KitEnv;

/**
 * 프로젝트의 docker compose 서비스를 화면에서 보고 켜고 끈다 (이 PC 의 개발용 컨테이너).
 * 사람이 버튼을 누를 때만 up·stop 을 실행하고, 지우기(down·rm)는 하지 않는다.
 */
final class Containers {
    private Containers() {
    }

    private static final String[] DIRS = {"", "monitoring", "docker", "infra", "ops"};
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 프로젝트 안의 compose 파일 (프로젝트 기준 상대 경로) */
    static List<String> files(Path dir) {
        List<String> out = new ArrayList<String>();
        for (String d : DIRS) {
            Path base = d.isEmpty() ? dir : dir.resolve(d);
            for (Map<String, String> s : DbDetect.composeServices(base)) {
                String rel = (d.isEmpty() ? "" : d + "/") + s.get("_file");
                if (!out.contains(rel)) {
                    out.add(rel);
                }
            }
        }
        return out;
    }

    /** {docker(쓸 수 있는지), services:[{file, service, image, kind(db·monitoring·app), state, ports}], error} */
    static Map<String, Object> list(KitEnv env, Path dir) {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> svcs = new ArrayList<Map<String, Object>>();
        boolean docker = true;
        String error = null;
        for (String rel : files(dir)) {
            Path f = dir.resolve(rel);
            Map<String, JsonNode> states = new LinkedHashMap<String, JsonNode>();
            if (docker) {
                try {
                    Map<String, Object> ps = run(env, f, 20, "ps", "-a", "--format", "json");
                    if (Boolean.TRUE.equals(ps.get("ok"))) {
                        for (JsonNode n : parsePs((String) ps.get("output"))) {
                            states.put(n.path("Service").asText(), n);
                        }
                    } else if ("nodocker".equals(ps.get("reason"))) {
                        docker = false;
                        r.put("installed", !Boolean.TRUE.equals(ps.get("missing")));
                        error = (String) ps.get("output");
                    } else {
                        error = (String) ps.get("output");
                    }
                } catch (IOException | InterruptedException e) {
                    error = e.getMessage();
                }
            }
            for (Map<String, String> s : DbDetect.composeServices(f.getParent())) {
                if (!f.getFileName().toString().equals(s.get("_file"))) {
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                String name = s.get("_service");
                JsonNode st = states.get(name);
                m.put("file", rel);
                m.put("service", name);
                m.put("image", s.get("image"));
                m.put("kind", kind(s.get("image")));
                m.put("state", st == null ? "none" : st.path("State").asText("none"));   // running · exited · created · none(만든 적 없음)
                m.put("health", st == null ? null : st.path("Health").asText(null));
                List<String> ports = new ArrayList<String>();
                if (st != null) {
                    for (JsonNode p : st.path("Publishers")) {
                        if (p.path("PublishedPort").asInt() > 0 && !ports.contains(String.valueOf(p.path("PublishedPort").asInt()))) {
                            ports.add(String.valueOf(p.path("PublishedPort").asInt()));
                        }
                    }
                }
                m.put("ports", ports);
                svcs.add(m);
            }
        }
        r.put("docker", docker);
        r.put("services", svcs);
        r.put("error", error);
        return r;
    }

    static String kind(String image) {
        String i = image == null ? "" : image.toLowerCase(Locale.ROOT);
        if (i.contains("mysql") || i.contains("mariadb") || i.contains("postgres") || i.contains("redis") || i.contains("mongo")) {
            return "db";
        }
        if (i.contains("prometheus") || i.contains("grafana") || i.contains("loki") || i.contains("exporter")) {
            return "monitoring";
        }
        return "app";
    }

    /** docker compose ps --format json: 버전에 따라 JSON 배열 한 줄 또는 줄마다 JSON */
    static List<JsonNode> parsePs(String out) {
        List<JsonNode> l = new ArrayList<JsonNode>();
        String t = out == null ? "" : out.trim();
        try {
            if (t.startsWith("[")) {
                for (JsonNode n : JSON.readTree(t)) {
                    l.add(n);
                }
                return l;
            }
            for (String line : t.split("\\R")) {
                if (line.trim().startsWith("{")) {
                    l.add(JSON.readTree(line));
                }
            }
        } catch (IOException ignored) {
            // 못 읽으면 상태 없이 보여 준다
        }
        return l;
    }

    /** op: up(켜기) · stop(끄기). service 가 비면 그 파일의 서비스 전부 */
    static Map<String, Object> act(KitEnv env, Path dir, String rel, String op, String service) throws IOException, InterruptedException {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        Path f = dir.resolve(rel == null ? "" : rel).normalize();
        if (rel == null || !f.startsWith(dir) || !files(dir).contains(rel)) {
            r.put("ok", false);
            r.put("output", "compose 파일을 찾지 못했어요: " + rel);
            return r;
        }
        List<String> args = new ArrayList<String>();
        if ("up".equals(op)) {
            args.addAll(Arrays.asList("up", "-d"));
        } else if ("stop".equals(op)) {
            args.add("stop");
        } else {
            r.put("ok", false);
            r.put("output", "모르는 동작: " + op);
            return r;
        }
        if (service != null && !service.isEmpty()) {
            if (!service.matches("[A-Za-z0-9_.-]+")) {
                r.put("ok", false);
                r.put("output", "서비스 이름이 이상해요");
                return r;
            }
            args.add(service);
        }
        return run(env, f, 300, args.toArray(new String[0]));
    }

    /** docker compose -f <파일> <args>. {ok, output, reason(nodocker)} */
    static Map<String, Object> run(KitEnv env, Path f, int timeoutSec, String... args) throws IOException, InterruptedException {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        List<String> cmd = new ArrayList<String>(Arrays.asList("docker", "compose", "-f", f.toString()));
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(f.getParent().toFile()).redirectErrorStream(true);
        pb.environment().put("PATH", AlertWatch.withToolPaths(pb.environment().get("PATH"), env.home()));
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            r.put("ok", false);
            r.put("reason", "nodocker");
            r.put("missing", true);
            r.put("output", "docker를 찾지 못했어요. Docker Desktop을 설치해 주세요");
            return r;
        }
        p.getOutputStream().close();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0 && buf.size() < 200000) {
                    buf.write(b, 0, n);
                }
            } catch (IOException ignored) {
                // 출력만 못 읽음
            }
        });
        reader.start();
        boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
        }
        reader.join(2000);
        String out = new String(buf.toByteArray(), StandardCharsets.UTF_8).trim();
        if (done && p.exitValue() != 0 && out.contains("Cannot connect to the Docker daemon")) {
            r.put("reason", "nodocker");
            out = "Docker가 꺼져 있어요. Docker Desktop을 켜 주세요";
        }
        r.put("ok", done && p.exitValue() == 0);
        r.put("output", done ? out : timeoutSec + "초 안에 끝나지 않았어요\n" + out);
        return r;
    }

    /** 사람이 누른 켜기 전에 Docker Desktop 을 띄우고 응답할 때까지 기다린다 (macOS·Windows). {ok, output} */
    static Map<String, Object> startDocker(KitEnv env) throws InterruptedException {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        if (dockerUp(env)) {
            r.put("ok", true);
            return r;
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> cmd;
        if (os.contains("mac")) {
            cmd = Arrays.asList("open", "-a", "Docker");
        } else if (os.contains("win")) {
            Path exe = java.nio.file.Paths.get(System.getenv().getOrDefault("ProgramFiles", "C:\\Program Files"), "Docker", "Docker", "Docker Desktop.exe");
            cmd = Arrays.asList(exe.toString());
        } else {
            r.put("ok", false);
            r.put("output", "이 OS에서는 Docker를 직접 켜 주세요");
            return r;
        }
        try {
            new ProcessBuilder(cmd).redirectErrorStream(true).start().getOutputStream().close();
        } catch (IOException e) {
            r.put("ok", false);
            r.put("output", "Docker Desktop을 찾지 못했어요");
            return r;
        }
        for (int i = 0; i < 45; i++) {
            Thread.sleep(2000);
            if (dockerUp(env)) {
                r.put("ok", true);
                return r;
            }
        }
        r.put("ok", false);
        r.put("output", "Docker가 90초 안에 켜지지 않았어요");
        return r;
    }

    static boolean dockerUp(KitEnv env) throws InterruptedException {
        ProcessBuilder pb = new ProcessBuilder("docker", "info", "--format", "{{.ServerVersion}}").redirectErrorStream(true);
        pb.environment().put("PATH", AlertWatch.withToolPaths(pb.environment().get("PATH"), env.home()));
        try {
            Process p = pb.start();
            p.getOutputStream().close();
            p.getInputStream().close();
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException e) {
            return false;
        }
    }

    static boolean exists(Path dir) {
        return !files(dir).isEmpty() && Files.isDirectory(dir);
    }
}
