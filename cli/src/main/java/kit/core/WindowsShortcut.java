package kit.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

/**
 * Windows 시작 메뉴의 "팀 AI 키트" 바로가기 (누르면 kit ui 화면이 열리고, 창을 닫으면 꺼진다).
 * 설치·업데이트 때 없으면 만들고, 제거 때 지운다. 터미널을 쓰지 않는 팀원도 화면을 열 수 있게 하려는 것.
 */
public final class WindowsShortcut {
    public static final String NAME = "팀 AI 키트.lnk";
    static final String ICON = "kit.ico";

    private WindowsShortcut() {}

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /** 테스트가 실제 시작 메뉴(%APPDATA%)를 건드리지 않게 바꿔 끼우는 경로 */
    static Path pathOverride;

    public static Path path() {
        if (pathOverride != null) {
            return pathOverride;
        }
        String appData = System.getenv("APPDATA");
        return appData == null ? null : Paths.get(appData, "Microsoft", "Windows", "Start Menu", "Programs", NAME);
    }

    /** 가짜 홈(KIT_HOME_DIR 시험 설치)이면 이 PC의 시작 메뉴를 건드리지 않는다 */
    static Path path(KitEnv env) {
        Path realHome = Paths.get(System.getProperty("user.home")).toAbsolutePath().normalize();
        if (pathOverride == null && !env.home().toAbsolutePath().normalize().equals(realHome)) {
            return null;
        }
        return path();
    }

    /** 마지막으로 만들기에 실패한 이유 (없으면 null) */
    public static String lastError;

    /** 없으면 만든다. 만들었으면 true. 실패하면 lastError 에 이유를 남긴다 */
    public static boolean ensure(KitEnv env) {
        lastError = null;
        Path lnk = path(env);
        Path cmd = env.kitDir().resolve("bin").resolve("kit.cmd");
        if (!isWindows() || lnk == null || !Files.exists(cmd)) {
            return false;
        }
        Path icon = cmd.getParent().resolve(ICON);
        boolean existed = Files.exists(lnk);
        try {
            // 아이콘이 새로 생기거나 바뀌면 이미 있는 바로가기도 다시 만든다 (아이콘 없이 만든 옛 바로가기 포함)
            if (!AppIcon.writeIfChanged(icon, AppIcon.ico()) && existed) {
                return false;
            }
        } catch (java.io.IOException e) {
            lastError = "아이콘을 쓰지 못했습니다: " + e;
            if (existed) {
                return false;
            }
        }
        String ps = "$s = (New-Object -ComObject WScript.Shell).CreateShortcut('" + q(lnk) + "'); "
                + "$s.TargetPath = '" + q(cmd) + "'; $s.Arguments = 'ui'; "
                + (Files.exists(icon) ? "$s.IconLocation = '" + q(icon) + ",0'; " : "")
                + "$s.WorkingDirectory = '" + q(cmd.getParent()) + "'; $s.Description = '팀 AI 키트 화면'; $s.Save()";
        try {
            Process p = new ProcessBuilder(powershell(), "-NoProfile", "-NonInteractive", "-Command", ps)
                    .redirectErrorStream(true).start();
            String out = new String(readAll(p.getInputStream()), java.nio.charset.Charset.defaultCharset()).trim();
            boolean done = p.waitFor(30, TimeUnit.SECONDS);
            if (done && p.exitValue() == 0 && Files.exists(lnk)) {
                lastError = null;
                return !existed;
            }
            lastError = !done ? "PowerShell 응답 없음 (30초)" : out.isEmpty() ? "종료 코드 " + p.exitValue() : out;
            return false;
        } catch (Exception e) {
            lastError = e.toString();
            return false;
        }
    }

    public static Path remove(KitEnv env, boolean dryRun) throws java.io.IOException {
        Path lnk = path(env);
        if (!isWindows() || lnk == null || !Files.exists(lnk)) {
            return null;
        }
        if (!dryRun) {
            Files.delete(lnk);
        }
        return lnk;
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) {
            buf.write(b, 0, n);
        }
        return buf.toByteArray();
    }

    private static String q(Path p) {
        return p.toString().replace("'", "''");   // PowerShell 작은따옴표 문자열
    }

    /**
     * PowerShell 실행 파일의 전체 경로. 키트를 띄운 환경의 PATH에 PowerShell 폴더가 없을 때가 있어서
     * (CreateProcess error=2) 이름만으로 부르지 않고 Windows 기본 위치를 먼저 찾는다.
     */
    public static String powershell() {
        String root = System.getenv("SystemRoot");
        if (root == null || root.isEmpty()) {
            root = "C:\\Windows";
        }
        java.io.File builtin = new java.io.File(root, "System32\\WindowsPowerShell\\v1.0\\powershell.exe");
        if (builtin.isFile()) {
            return builtin.getAbsolutePath();
        }
        for (String dir : kit.core.WindowsShortcut.pathEnv().split(java.io.File.pathSeparator)) {
            for (String n : new String[]{"powershell.exe", "pwsh.exe"}) {
                java.io.File f = new java.io.File(dir, n);
                if (f.isFile()) {
                    return f.getAbsolutePath();
                }
            }
        }
        String pf = System.getenv("ProgramFiles");
        java.io.File pwsh = new java.io.File(pf == null ? "C:\\Program Files" : pf, "PowerShell\\7\\pwsh.exe");
        return pwsh.isFile() ? pwsh.getAbsolutePath() : "powershell.exe";
    }

    /**
     * PATH 값. Windows의 변수 이름은 보통 "Path"인데 System.getenv()가 돌려주는 Map은 대소문자를 구분해서
     * getenv().get("PATH")는 빈 값이 된다. System.getenv(이름)은 대소문자를 가리지 않으므로 이걸 쓴다.
     */
    public static String pathEnv() {
        String p = System.getenv("PATH");
        return p == null ? "" : p;
    }
}
