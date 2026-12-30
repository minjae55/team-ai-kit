package kit.core;

/** 테스트용 연결점: 시작 메뉴 바로가기 경로를 임시 폴더로 바꾼다 (null 이면 실제 %APPDATA%) */
public final class WindowsShortcutTestHook {
    private WindowsShortcutTestHook() {}

    public static void path(java.nio.file.Path p) {
        WindowsShortcut.pathOverride = p;
    }
}
