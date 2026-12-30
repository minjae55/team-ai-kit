package kit.command;

/** 테스트용 연결점: 실제 Windows 사용자 PATH(레지스트리)를 건드리는 PowerShell 을 끈다 */
public final class UninstallCommandTestHook {
    private UninstallCommandTestHook() {}

    public static void userPathOff(boolean off) {
        UninstallCommand.userPathOff = off;
    }
}
