package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kit.core.AlertWatch;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 태스크 미리보기: Claude Code의 미리보기처럼 프로젝트의 .claude/launch.json에 적힌 개발 서버를 띄우고
 * 화면 오른쪽 칸에 그 주소(localhost)를 보여 준다. 같은 형식이라 Claude Code에서 쓰던 설정을 그대로 쓴다.
 * 설정 파일의 명령을 실행하는 것이므로 처음 띄울 때는 사람이 [실행]을 누르고, 이미 떠 있는 포트면 새로 띄우지 않는다.
 */
public final class DevPreview {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Server> SERVERS = new ConcurrentHashMap<String, Server>();

    /** claude.cmd·npm.cmd처럼 cmd.exe를 거치는 실행 파일이 있어서, 명령으로 해석될 문자는 받지 않는다 */
    private static final Pattern UNSAFE = Pattern.compile("[&|<>^%\"\\r\\n`]");
    private static final Pattern EXE = Pattern.compile("[A-Za-z0-9._/\\\\:+-]{1,200}");

    static final class Server {
        String name;
        String url;
        int port;
        volatile String state = "starting";
        volatile Process process;
        final List<String> log = new ArrayList<String>();
    }

    private DevPreview() {
    }

    /** 설정 하나 */
    static final class Conf {
        String name;
        String exe;
        List<String> args = new ArrayList<String>();
        int port;
        String url;
    }

    static List<Conf> read(Path root) throws IOException {
        List<Conf> out = new ArrayList<Conf>();
        Path f = root.resolve(".claude").resolve("launch.json");
        if (!Files.isRegularFile(f)) {
            return out;
        }
        JsonNode d;
        try {
            d = JSON.readTree(f.toFile());
        } catch (IOException e) {
            throw new IllegalArgumentException(".claude/launch.json을 읽지 못했어요: " + e.getMessage());
        }
        for (JsonNode c : d.path("configurations")) {
            Conf x = new Conf();
            x.name = c.path("name").asText("").trim();
            x.exe = c.path("runtimeExecutable").asText("").trim();
            for (JsonNode a : c.path("runtimeArgs")) {
                x.args.add(a.asText());
            }
            x.port = c.path("port").asInt(0);
            x.url = c.path("url").asText("").trim();
            if (!x.name.isEmpty()) {
                out.add(x);
            }
            if (out.size() >= 20) {
                break;
            }
        }
        return out;
    }

    /** 화면에 보일 주소. 이 PC의 주소(localhost)만 연다 */
    static String urlOf(Conf c) {
        if (!c.url.isEmpty()) {
            if (!c.url.matches("(?i)https?://(localhost|127\\.0\\.0\\.1|\\[::1\\]|[a-z0-9-]+\\.localhost)(:[0-9]{1,5})?(/[^\\s\"'<>]*)?")) {
                throw new IllegalArgumentException("미리보기는 이 PC의 주소(localhost)만 열어요: " + c.url);
            }
            return c.url;
        }
        if (c.port < 1 || c.port > 65535) {
            throw new IllegalArgumentException("'" + c.name + "' 설정에 port가 없어요");
        }
        return "http://localhost:" + c.port;
    }

    static String commandText(Conf c) {
        return c.exe.isEmpty() ? "(이미 떠 있는 서버에 연결)" : (c.exe + " " + String.join(" ", c.args)).trim();
    }

    public static Map<String, Object> status(String id, Path root) throws IOException {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> confs = new ArrayList<Map<String, Object>>();
        String err = null;
        try {
            for (Conf c : read(root)) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("name", c.name);
                m.put("command", commandText(c));
                m.put("port", c.port);
                confs.add(m);
            }
        } catch (IllegalArgumentException e) {
            err = e.getMessage();
        }
        out.put("configs", confs);
        out.put("error", err);
        Server s = SERVERS.get(id);
        if (s != null) {
            Map<String, Object> r = new LinkedHashMap<String, Object>();
            r.put("name", s.name);
            r.put("url", s.url);
            r.put("state", s.state);
            synchronized (s.log) {
                r.put("log", new ArrayList<String>(s.log.subList(Math.max(0, s.log.size() - 15), s.log.size())));
            }
            out.put("server", r);
        }
        return out;
    }

    public static synchronized Map<String, Object> start(String id, Path root, String name) throws IOException {
        Conf c = null;
        for (Conf x : read(root)) {
            if (name == null || name.isEmpty() || x.name.equals(name)) {
                c = x;
                break;
            }
        }
        if (c == null) {
            throw new IllegalArgumentException(".claude/launch.json에 미리보기 설정이 없어요");
        }
        String url = urlOf(c);
        stop(id);
        Server s = new Server();
        s.name = c.name;
        s.url = url;
        s.port = portOf(url);
        SERVERS.put(id, s);
        if (c.exe.isEmpty() || listening(s.port)) {
            s.state = listening(s.port) ? "ready" : "down";
            line(s, c.exe.isEmpty() ? "설정에 명령이 없어 떠 있는 서버에 연결해요" : "포트 " + s.port + "에 이미 서버가 떠 있어 그대로 써요");
            return status(id, root);
        }
        if (!EXE.matcher(c.exe).matches() || UNSAFE.matcher(c.exe).find()) {
            throw new IllegalArgumentException("실행 파일 이름이 올바르지 않아요: " + c.exe);
        }
        for (String a : c.args) {
            if (UNSAFE.matcher(a).find()) {
                throw new IllegalArgumentException("runtimeArgs에 쓸 수 없는 문자(& | < > ^ % \" `)가 있어요: " + a);
            }
        }
        String path = AlertWatch.withToolPaths(System.getenv("PATH"), java.nio.file.Paths.get(System.getProperty("user.home")));
        List<String> cmd = new ArrayList<String>();
        cmd.add(c.exe.contains("/") || c.exe.contains("\\") ? root.resolve(c.exe).normalize().toString() : AlertWatch.resolveExecutable(c.exe, path));
        cmd.addAll(c.args);
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(root.toFile()).redirectErrorStream(true);
        pb.environment().put("PATH", path);
        pb.environment().put("BROWSER", "none");   // 개발 서버가 브라우저 창을 따로 열지 않게
        line(s, "실행: " + commandText(c));
        try {
            s.process = pb.start();
        } catch (IOException e) {
            s.state = "exited";
            line(s, "실행하지 못했어요: " + e.getMessage());
            return status(id, root);
        }
        s.process.getOutputStream().close();
        final Server srv = s;
        Thread reader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(srv.process.getInputStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) {
                    line(srv, l);
                }
            } catch (IOException ignored) {
                // 꺼짐
            }
        }, "kit-preview-log");
        reader.setDaemon(true);
        reader.start();
        Thread waiter = new Thread(() -> {
            long until = System.currentTimeMillis() + 120_000;
            while (System.currentTimeMillis() < until && SERVERS.get(id) == srv) {
                if (listening(srv.port)) {
                    srv.state = "ready";
                    return;
                }
                if (!srv.process.isAlive()) {
                    srv.state = "exited";
                    line(srv, "서버가 꺼졌어요 (종료 코드 " + srv.process.exitValue() + ")");
                    return;
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
            }
            if ("starting".equals(srv.state)) {
                srv.state = "exited";
                line(srv, "2분 안에 포트 " + srv.port + "가 열리지 않았어요. launch.json의 port가 맞는지 확인하세요");
            }
        }, "kit-preview-wait");
        waiter.setDaemon(true);
        waiter.start();
        return status(id, root);
    }

    public static void stop(String id) {
        Server s = SERVERS.remove(id);
        if (s != null && s.process != null) {
            ChatRunner.killTree(s.process);
        }
    }

    public static void stopAll() {
        for (String id : new ArrayList<String>(SERVERS.keySet())) {
            stop(id);
        }
    }

    static int portOf(String url) {
        java.util.regex.Matcher m = Pattern.compile("^[a-z]+://[^/:]+(?::([0-9]+))?").matcher(url.toLowerCase(java.util.Locale.ROOT));
        if (m.find() && m.group(1) != null) {
            return Integer.parseInt(m.group(1));
        }
        return url.toLowerCase(java.util.Locale.ROOT).startsWith("https") ? 443 : 80;
    }

    static boolean listening(int port) {
        if (port < 1 || port > 65535) {
            return false;
        }
        // localhost가 IPv6(::1)로만 열리는 개발 서버(Node 17+ Vite 등)도 있다
        for (String host : new String[]{"127.0.0.1", "::1"}) {
            try (Socket so = new Socket()) {
                so.connect(new InetSocketAddress(host, port), 300);
                return true;
            } catch (IOException e) {
                // 다음 주소
            }
        }
        return false;
    }

    private static void line(Server s, String l) {
        synchronized (s.log) {
            s.log.add(l.length() > 300 ? l.substring(0, 300) + "…" : l);
            if (s.log.size() > 200) {
                s.log.remove(0);
            }
        }
    }
}
