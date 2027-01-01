package kit.command;

import kit.core.KitEnv;
import kit.ui.UiServer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

@Command(name = "ui", description = "브라우저에서 kit 화면을 연다 (내 PC에서만 열림, 끝내려면 Ctrl+C)")
public class UiCommand extends Common implements Callable<Integer> {

    @Option(names = "--port", description = "포트 (기본: 비어 있는 포트 자동 선택)")
    int port;

    @Option(names = "--no-open", description = "브라우저를 자동으로 열지 않는다")
    boolean noOpen;

    @Option(names = "--background", description = "화면 서버를 뒤에서 띄우고 바로 끝난다 (설치 직후나 AI가 대신 열 때)")
    boolean background;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        // 이미 떠 있는 화면이 있으면 그걸 연다. 새 포트로 또 띄우면 서버가 쌓이고, 브라우저 기록(포트마다 따로)이 비어
        // 개인/팀 선택 같은 첫 화면이 매번 다시 뜬다. 업데이트 뒤 다시 켜는 서버 자신(KIT_UI_TOKEN)과 포트를 정한 경우는 제외
        if (port == 0 && System.getenv("KIT_UI_TOKEN") == null && reuseRunning(env)) {
            return 0;
        }
        // AI 도구가 실행하면(터미널 창 없음) 명령이 끝날 때 화면도 같이 꺼져 링크가 안 열린다 → 알아서 뒤에서 띄운다.
        // 사람이 터미널·시작 메뉴에서 열면 지금처럼 창에 붙어 있다. 다시 켜기·뒤에서 띄운 서버 자신(KIT_UI_TOKEN)은 그대로
        if (background || (System.console() == null && System.getenv("KIT_UI_TOKEN") == null)) {
            return startInBackground(env);
        }
        String keep = System.getenv("KIT_UI_TOKEN");   // 업데이트 뒤 다시 켤 때: 같은 열쇠로, 포트가 빌 때까지 잠깐 기다린다
        UiServer server = new UiServer(env, keep);
        int p = -1;
        for (int i = 0; ; i++) {
            try {
                p = server.start(port != 0 ? port : preferredPortIfFree());
                break;
            } catch (java.net.BindException e) {
                if (keep == null || port == 0 || i >= 40) {
                    throw e;
                }
                Thread.sleep(250);
            }
        }
        String url = "http://127.0.0.1:" + p + "/?t=" + server.token();
        stdout.println("kit 화면: " + url);
        stdout.println("이 창을 닫거나 Ctrl+C 를 누르면 화면도 꺼집니다");
        if (!noOpen) {
            open(url);
        }
        java.nio.file.Path running = env.kitDir().resolve("ui-server.json");
        System.setProperty("kit.ui.port", String.valueOf(p));   // 이 화면에서 실행한 완전 삭제가 자기 자신을 끄려 하지 않게
        try {
            java.nio.file.Files.write(running, ("{\"port\":" + p + ",\"token\":\"" + server.token() + "\"}\n").getBytes("UTF-8"));
        } catch (java.io.IOException ignored) {
            // 기록을 못 남기면 완전 삭제가 이 화면을 대신 끄지 못할 뿐
        }
        final int myPort = p;
        CountDownLatch done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            try {
                if (new String(java.nio.file.Files.readAllBytes(running), "UTF-8").contains("\"port\":" + myPort + ",")) {
                    java.nio.file.Files.deleteIfExists(running);
                }
            } catch (java.io.IOException ignored) {
                // 이미 지워짐
            }
            done.countDown();
        }));
        done.await();
        return 0;
    }

    /** 같은 kit.jar 로 화면 서버를 따로 띄우고, 응답할 때까지 기다렸다가 주소를 알려 준다 */
    private int startInBackground(KitEnv env) throws Exception {
        String token = UiServer.newToken();
        int p = port != 0 ? port : preferredPortIfFree();
        if (p == 0) {
            try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
                p = ss.getLocalPort();
            }
        }
        String jar = java.nio.file.Paths.get(UiCommand.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        String javaExe = java.nio.file.Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        java.util.List<String> args = new java.util.ArrayList<String>(java.util.Arrays.asList(javaExe, "-jar", jar,
                "--home", env.home().toString(), "--repo", env.repoUrl(), "ui", "--port", String.valueOf(p)));
        if (noOpen) {
            args.add("--no-open");
        }
        java.util.List<String> cmd = new java.util.ArrayList<String>();
        if (kit.core.WindowsShortcut.isWindows()) {
            StringBuilder line = new StringBuilder("start \"팀 AI 키트\" /min");   // 창을 닫으면 화면도 꺼진다
            for (String a : args) {
                line.append(" \"").append(a).append("\"");
            }
            cmd.addAll(java.util.Arrays.asList("cmd", "/c", line.toString()));
        } else {
            if (new java.io.File("/usr/bin/setsid").canExecute()) {
                cmd.add("/usr/bin/setsid");   // 띄운 터미널·AI 도구가 끝나도 같이 꺼지지 않게
            }
            cmd.add("nohup");
            cmd.addAll(args);
        }
        java.nio.file.Files.createDirectories(env.kitDir());
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true)
                .redirectOutput(env.kitDir().resolve("ui.log").toFile());
        pb.environment().put("KIT_UI_TOKEN", token);
        pb.start().getOutputStream().close();
        String url = "http://127.0.0.1:" + p + "/?t=" + token;
        for (int i = 0; i < 60; i++) {
            Thread.sleep(250);
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + p + "/api/state").openConnection();
                c.setRequestProperty("X-Kit-Token", token);
                c.setConnectTimeout(500);
                if (c.getResponseCode() == 200) {
                    stdout.println("kit 화면: " + url);
                    stdout.println(noOpen ? "브라우저에서 위 주소를 여세요." : "브라우저에 화면을 열었습니다. 안 보이면 위 주소를 여세요.");
                    stdout.println("화면은 뒤에서 계속 켜져 있습니다. 브라우저 탭을 닫았다면 다시 열 때: kit ui");
                    return 0;
                }
            } catch (java.io.IOException notYet) {
                // 아직 뜨는 중
            }
        }
        stdout.println("[오류] 화면 서버가 15초 안에 뜨지 않았습니다. 기록: " + env.kitDir().resolve("ui.log"));
        return 1;
    }

    /** 화면 주소를 늘 같게 해서 브라우저 기록(화면 설정·첫 화면 선택)이 이어지게 하는 기본 포트. 다른 프로그램이 쓰면 빈 포트 */
    static final int PREFERRED_PORT = 47815;

    static int preferredPortIfFree() {
        try (java.net.ServerSocket ss = new java.net.ServerSocket(PREFERRED_PORT, 1, java.net.InetAddress.getLoopbackAddress())) {
            return PREFERRED_PORT;
        } catch (java.io.IOException busy) {
            return 0;
        }
    }

    /** ui-server.json 의 화면이 응답하면 그 주소를 열고 true */
    private boolean reuseRunning(KitEnv env) {
        java.nio.file.Path running = env.kitDir().resolve("ui-server.json");
        try {
            String json = new String(java.nio.file.Files.readAllBytes(running), "UTF-8");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"port\":(\\d+),\"token\":\"([^\"]+)\"").matcher(json);
            if (!m.find()) {
                return false;
            }
            String p = m.group(1), token = m.group(2);
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + p + "/api/state").openConnection();
            c.setRequestProperty("X-Kit-Token", token);
            c.setConnectTimeout(500);
            c.setReadTimeout(15000);
            if (c.getResponseCode() != 200) {
                return false;
            }
            String url = "http://127.0.0.1:" + p + "/?t=" + token;
            stdout.println("kit 화면: " + url);
            stdout.println("이미 켜져 있는 화면을 열었습니다" + (noOpen ? " (브라우저에서 위 주소를 여세요)" : ""));
            if (!noOpen) {
                open(url);
            }
            return true;
        } catch (Exception notRunning) {
            return false;
        }
    }

    private void open(String url) {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!"0".equals(System.getenv("KIT_UI_APP")) && openAppWindow(os, url)) {
            return;
        }
        if (os.contains("win")) {
            // Windows: Java 내장 기능으로 기본 브라우저를 열고, 안 되면 start 명령으로
            try {
                if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                    java.awt.Desktop.getDesktop().browse(new java.net.URI(url));
                    return;
                }
            } catch (Exception | Error ignored) {
                // 아래 start 로
            }
            try {
                new ProcessBuilder("cmd", "/c", "start", "\"\"", url).start();
                return;
            } catch (Exception ignored) {
                // 아래 안내로
            }
            stdout.println("브라우저를 열지 못했습니다. 위 주소를 브라우저에 붙여 넣으세요");
            return;
        }
        String[] cmd = os.contains("mac") ? new String[]{"open", url} : new String[]{"xdg-open", url};
        try {
            new ProcessBuilder(cmd).inheritIO().start();
        } catch (Exception e) {
            stdout.println("브라우저를 열지 못했습니다. 위 주소를 직접 여세요");
        }
    }
    /**
     * 크롬 계열 브라우저의 앱 모드(--app)로 주소창·탭 없는 창을 띄워 프로그램처럼 보이게 한다.
     * 그런 브라우저가 없으면 false → 기본 브라우저 탭으로 연다. 끄려면 KIT_UI_APP=0
     */
    static boolean openAppWindow(String os, String url) {
        java.util.List<String> cmd = appWindowCommand(os, url, System.getProperty("user.home"));
        if (cmd == null) {
            return false;
        }
        try {
            new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(new java.io.File(os.contains("win") ? "NUL" : "/dev/null")).start();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static java.util.List<String> appWindowCommand(String os, String url, String home) {
        String[] flags = {"--app=" + url, "--window-size=1280,860"};
        if (os.contains("mac")) {
            // 이미 켜진 브라우저에도 인자를 넘기려면 -n (새 실행이 기존 브라우저에 창을 맡기고 바로 끝남)
            for (String name : new String[]{"Google Chrome", "Microsoft Edge", "Brave Browser", "Chromium", "Whale"}) {
                for (String dir : new String[]{"/Applications", home + "/Applications"}) {
                    if (new java.io.File(dir, name + ".app").isDirectory()) {
                        java.util.List<String> c = new java.util.ArrayList<String>(java.util.Arrays.asList("open", "-na", dir + "/" + name + ".app", "--args"));
                        c.addAll(java.util.Arrays.asList(flags));
                        return c;
                    }
                }
            }
            return null;
        }
        java.util.List<java.io.File> candidates = new java.util.ArrayList<java.io.File>();
        if (os.contains("win")) {
            for (String root : new String[]{System.getenv("ProgramFiles(x86)"), System.getenv("ProgramFiles"), System.getenv("LOCALAPPDATA")}) {
                if (root != null) {
                    candidates.add(new java.io.File(root, "Microsoft\\Edge\\Application\\msedge.exe"));
                    candidates.add(new java.io.File(root, "Google\\Chrome\\Application\\chrome.exe"));
                }
            }
        } else {
            for (String dir : kit.core.WindowsShortcut.pathEnv().split(java.io.File.pathSeparator)) {
                for (String n : new String[]{"google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge"}) {
                    candidates.add(new java.io.File(dir, n));
                }
            }
        }
        for (java.io.File f : candidates) {
            if (f.isFile() && f.canExecute()) {
                java.util.List<String> c = new java.util.ArrayList<String>();
                c.add(f.getAbsolutePath());
                c.addAll(java.util.Arrays.asList(flags));
                return c;
            }
        }
        return null;
    }
}
