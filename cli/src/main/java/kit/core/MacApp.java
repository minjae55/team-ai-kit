package kit.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * macOS의 "팀 AI 키트" 앱 (~/Applications/팀 AI 키트.app). Windows 시작 메뉴 바로가기와 같은 역할:
 * Spotlight·Launchpad에서 찾아 누르면 kit ui 화면이 열린다. 터미널을 쓰지 않는 팀원도 화면을 열 수 있게 하려는 것.
 * 설치·업데이트 때 없거나 내용이 옛것이면 만들고, 제거 때 지운다. 내 PC에서 만든 앱이라 다운로드 격리 표시가 붙지 않는다.
 */
public final class MacApp {
    public static final String NAME = "팀 AI 키트.app";
    static final String EXEC = "kit-ui";
    static final String ICON = "AppIcon.icns";

    private MacApp() {}

    public static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase().contains("mac");
    }

    public static Path path(KitEnv env) {
        return env.home().resolve("Applications").resolve(NAME);
    }

    /** 마지막으로 만들기에 실패한 이유 (없으면 null) */
    public static String lastError;

    /** 없으면 만든다(내용이 옛것이면 고친다). 새로 만들었으면 true. 실패하면 lastError 에 이유를 남긴다 */
    public static boolean ensure(KitEnv env) {
        lastError = null;
        Path kit = env.kitDir().resolve("bin").resolve("kit");
        if (!isMac() || !Files.exists(kit)) {
            return false;
        }
        Path app = path(env);
        Path exec = app.resolve("Contents").resolve("MacOS").resolve(EXEC);
        Path plist = app.resolve("Contents").resolve("Info.plist");
        Path icon = app.resolve("Contents").resolve("Resources").resolve(ICON);
        String script = script(kit);
        try {
            boolean existed = Files.exists(exec);
            boolean iconChanged = AppIcon.writeIfChanged(icon, AppIcon.icns());
            boolean plistChanged = AppIcon.writeIfChanged(plist, PLIST.getBytes(StandardCharsets.UTF_8));
            if (iconChanged || plistChanged) {
                // Finder·Dock은 앱 폴더의 수정 시각이 바뀌어야 아이콘을 다시 읽는다
                Files.setLastModifiedTime(app, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
            }
            if (existed && script.equals(new String(Files.readAllBytes(exec), StandardCharsets.UTF_8))) {
                return false;
            }
            Files.createDirectories(exec.getParent());
            Files.write(exec, script.getBytes(StandardCharsets.UTF_8));
            if (!exec.toFile().setExecutable(true, false)) {
                lastError = "실행 권한을 주지 못했습니다: " + exec;
                return false;
            }
            return !existed;
        } catch (Exception e) {
            lastError = e.toString();
            return false;
        }
    }

    public static Path remove(KitEnv env, boolean dryRun) throws java.io.IOException {
        Path app = path(env);
        if (!Files.exists(app)) {
            return null;
        }
        if (!dryRun) {
            try (java.util.stream.Stream<Path> walk = Files.walk(app)) {
                java.util.List<Path> all = new java.util.ArrayList<Path>();
                walk.forEach(all::add);
                java.util.Collections.reverse(all);
                for (Path p : all) {
                    Files.delete(p);
                }
            }
        }
        return app;
    }

    /**
     * Finder에서 연 앱은 터미널의 PATH를 물려받지 않는다(/usr/bin:/bin 정도). Homebrew·사용자 폴더에 깐 Java도
     * 찾게 java_home과 흔한 위치를 앞에 붙이고, 실패하면 알림 창으로 이유를 보여 준다.
     */
    static String script(Path kit) {
        String k = kit.toString().replace("'", "'\\''");
        return "#!/bin/bash\n"
                + "# team-ai-kit이 만든 파일: 누르면 kit ui 화면을 연다. 지우려면 kit uninstall\n"
                + "export PATH=\"/opt/homebrew/bin:/usr/local/bin:$PATH\"\n"
                + "jh=\"$(/usr/libexec/java_home 2>/dev/null)\" && export JAVA_HOME=\"$jh\" && export PATH=\"$jh/bin:$PATH\"\n"
                + "out=\"$('" + k + "' ui --background 2>&1)\" || /usr/bin/osascript -e 'on run argv' "
                + "-e 'display alert \"팀 AI 키트 화면을 열지 못했어요\" message (item 1 of argv)' -e 'end run' \"$out\"\n";
    }

    private static final String PLIST = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
            + "<plist version=\"1.0\">\n<dict>\n"
            + "  <key>CFBundleName</key><string>팀 AI 키트</string>\n"
            + "  <key>CFBundleDisplayName</key><string>팀 AI 키트</string>\n"
            + "  <key>CFBundleIdentifier</key><string>io.github.team-ai-kit.ui</string>\n"
            + "  <key>CFBundleExecutable</key><string>" + EXEC + "</string>\n"
            + "  <key>CFBundleIconFile</key><string>AppIcon</string>\n"
            + "  <key>CFBundlePackageType</key><string>APPL</string>\n"
            + "  <key>CFBundleShortVersionString</key><string>1.0</string>\n"
            + "  <key>LSUIElement</key><true/>\n"
            + "</dict>\n</plist>\n";
}
