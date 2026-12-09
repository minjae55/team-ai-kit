package kit.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * AI 도구와 상관없이 도는 자동 업데이트: 운영체제 예약 작업이 6시간마다 `kit sync --background`를 실행한다.
 * Claude Code 훅은 Claude Code를 열 때만 돌아서 Codex·Gemini만 쓰는 사람은 업데이트를 못 받았다.
 * - macOS: ~/Library/LaunchAgents/{@value #LABEL}.plist (launchd)
 * - Windows: 작업 스케줄러 "{@value #WIN_TASK}" + ~/.kit/bin/kit-sync.vbs (창이 뜨지 않게 wscript로 실행)
 * - Linux: crontab 한 줄 (# team-ai-kit 표시)
 * 켜 두었는지는 ~/.kit/auto-sync 표시 파일로 본다. 시험(가짜 홈)에서는 파일만 쓰고 운영체제에는 등록하지 않는다.
 */
public final class AutoSync {
    public static final String LABEL = "io.github.team-ai-kit.sync";
    public static final String WIN_TASK = "TeamAIKit Sync";
    static final String CRON_MARK = "# team-ai-kit";
    static final int HOURS = 6;

    private final KitEnv env;

    public AutoSync(KitEnv env) {
        this.env = env;
    }

    public boolean enabled() {
        return Files.exists(marker());
    }

    /** 켠다. 운영체제 등록이 실패하면 이유를 담아 예외를 던진다 */
    public void enable() throws IOException {
        Path kit = kitCommand();
        if (os().equals("mac")) {
            Path plist = plist();
            Files.createDirectories(plist.getParent());
            Files.write(plist, plistText(kit).getBytes(StandardCharsets.UTF_8));
            if (real()) {
                run(Arrays.asList("launchctl", "unload", plist.toString()));   // 옛 등록이 있으면 내리고 다시
                check(run(Arrays.asList("launchctl", "load", "-w", plist.toString())), "launchctl load");
            }
        } else if (os().equals("windows")) {
            Path vbs = env.kitDir().resolve("bin").resolve("kit-sync.vbs");
            Files.createDirectories(vbs.getParent());
            Files.write(vbs, ("\uFEFF" + vbsText(kit)).getBytes(StandardCharsets.UTF_16LE));   // BOM: 한글 사용자 폴더 경로도 읽게
            if (real()) {
                check(run(Arrays.asList("schtasks", "/Create", "/F", "/SC", "HOURLY", "/MO", String.valueOf(HOURS),
                        "/TN", WIN_TASK, "/TR", "wscript.exe \"" + vbs + "\"")), "schtasks /Create");
            }
        } else if (real()) {
            String now = cronWithout(run(Arrays.asList("crontab", "-l")));
            check(runInput(Arrays.asList("crontab", "-"), now + cronLine(kit) + "\n"), "crontab");
        }
        Files.createDirectories(env.kitDir());
        Files.write(marker(), (os() + " 6시간마다 kit sync --background\n").getBytes(StandardCharsets.UTF_8));
    }

    public void disable() throws IOException {
        if (os().equals("mac")) {
            Path plist = plist();
            if (Files.exists(plist)) {
                if (real()) {
                    run(Arrays.asList("launchctl", "unload", "-w", plist.toString()));
                }
                Files.delete(plist);
            }
        } else if (os().equals("windows")) {
            if (real() && enabled()) {
                run(Arrays.asList("schtasks", "/Delete", "/F", "/TN", WIN_TASK));
            }
            Files.deleteIfExists(env.kitDir().resolve("bin").resolve("kit-sync.vbs"));
        } else if (real() && enabled()) {
            Result cur = run(Arrays.asList("crontab", "-l"));
            if (cur.code == 0 && cur.out.contains(CRON_MARK)) {
                runInput(Arrays.asList("crontab", "-"), cronWithout(cur));
            }
        }
        Files.deleteIfExists(marker());
    }

    /** 사람이 읽는 설명 (상태 표시용) */
    public static String describe() {
        String os = os();
        return os.equals("mac") ? "launchd" : os.equals("windows") ? "작업 스케줄러" : "crontab";
    }

    Path marker() {
        return env.kitDir().resolve("auto-sync");
    }

    Path plist() {
        return env.home().resolve("Library").resolve("LaunchAgents").resolve(LABEL + ".plist");
    }

    private Path kitCommand() {
        return env.kitDir().resolve("bin").resolve(os().equals("windows") ? "kit.cmd" : "kit");
    }

    /** 가짜 홈(시험)이면 운영체제에 등록하지 않는다 */
    private boolean real() {
        return env.home().toAbsolutePath().normalize().equals(Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize());
    }

    static String os() {
        String n = System.getProperty("os.name", "").toLowerCase();
        return n.contains("mac") ? "mac" : n.contains("win") ? "windows" : "linux";
    }

    /** launchd는 터미널 PATH를 물려받지 않는다 → 앱과 같은 방식으로 Java를 찾게 bash로 감싼다 */
    static String plistText(Path kit) {
        String cmd = "export PATH=\"/opt/homebrew/bin:/usr/local/bin:$PATH\"; "
                + "jh=\"$(/usr/libexec/java_home 2>/dev/null)\" && export PATH=\"$jh/bin:$PATH\"; "
                + "exec '" + kit.toString().replace("'", "'\\''") + "' sync --background --if-older-than " + (HOURS - 1) + "h";
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "  <key>Label</key><string>" + LABEL + "</string>\n"
                + "  <key>ProgramArguments</key><array><string>/bin/bash</string><string>-c</string><string>" + xml(cmd) + "</string></array>\n"
                + "  <key>StartInterval</key><integer>" + HOURS * 3600 + "</integer>\n"
                + "  <key>RunAtLoad</key><true/>\n"
                + "  <key>StandardOutPath</key><string>/dev/null</string>\n"
                + "  <key>StandardErrorPath</key><string>/dev/null</string>\n"
                + "</dict>\n</plist>\n";
    }

    static String vbsText(Path kitCmd) {
        return "' team-ai-kit 자동 업데이트 (창 없이 실행). 끄려면 kit auto off\r\n"
                + "CreateObject(\"WScript.Shell\").Run \"\"\"" + kitCmd + "\"\" sync --background --if-older-than " + (HOURS - 1) + "h\", 0, False\r\n";
    }

    static String cronLine(Path kit) {
        return "17 */" + HOURS + " * * * '" + kit.toString().replace("'", "'\\''") + "' sync --background --if-older-than "
                + (HOURS - 1) + "h >/dev/null 2>&1 " + CRON_MARK;
    }

    private static String cronWithout(Result cur) {
        if (cur.code != 0) {
            return "";   // crontab이 아직 없음
        }
        StringBuilder b = new StringBuilder();
        for (String line : cur.out.split("\n")) {
            if (!line.contains(CRON_MARK) && !line.isEmpty()) {
                b.append(line).append('\n');
            }
        }
        return b.toString();
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static final class Result {
        int code;
        String out = "";
    }

    private static void check(Result r, String what) throws IOException {
        if (r.code != 0) {
            throw new IOException(what + " 실패 (종료 코드 " + r.code + "): " + r.out.trim());
        }
    }

    private static Result run(List<String> cmd) {
        return runInput(cmd, null);
    }

    private static Result runInput(List<String> cmd, String input) {
        Result r = new Result();
        try {
            Process p = new ProcessBuilder(new ArrayList<String>(cmd)).redirectErrorStream(true).start();
            if (input != null) {
                p.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
            }
            p.getOutputStream().close();
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = p.getInputStream().read(b)) > 0) {
                buf.write(b, 0, n);
            }
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroy();
                r.code = -1;
                r.out = "응답 없음 (30초)";
                return r;
            }
            r.code = p.exitValue();
            r.out = new String(buf.toByteArray(), java.nio.charset.Charset.defaultCharset());
        } catch (IOException | InterruptedException e) {
            r.code = -1;
            r.out = e.toString();
        }
        return r;
    }
}
