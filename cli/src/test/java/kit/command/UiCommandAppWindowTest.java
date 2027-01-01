package kit.command;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class UiCommandAppWindowTest {

    @Test
    void macUsesChromeFamilyAppModeFromUserApplications(@TempDir Path home) throws Exception {
        Files.createDirectories(home.resolve("Applications").resolve("Brave Browser.app"));
        List<String> cmd = UiCommand.appWindowCommand("mac os x", "http://127.0.0.1:1/?t=x", home.toString());
        if (new java.io.File("/Applications/Google Chrome.app").isDirectory()
                || new java.io.File("/Applications/Microsoft Edge.app").isDirectory()
                || new java.io.File("/Applications/Brave Browser.app").isDirectory()) {
            // 이 PC의 /Applications 에 있는 브라우저가 먼저 잡힌다
            assertEquals("open", cmd.get(0));
        } else {
            assertEquals(home + "/Applications/Brave Browser.app", cmd.get(2));
        }
        assertEquals("-na", cmd.get(1));
        assertEquals("--app=http://127.0.0.1:1/?t=x", cmd.get(4));
    }

    @Test
    void macWithoutChromeFamilyFallsBackToDefaultBrowser(@TempDir Path home) {
        if (new java.io.File("/Applications").isDirectory()) {
            return;   // 실제 macOS에서는 /Applications 를 바꿔 끼울 수 없어 이 경우만 CI(Linux)에서 본다
        }
        assertNull(UiCommand.appWindowCommand("mac os x", "http://x", home.toString()));
    }

    @Test
    void preferredPortFallsBackWhenAnotherProgramUsesIt() throws Exception {
        java.net.ServerSocket other;
        try {
            other = new java.net.ServerSocket(UiCommand.PREFERRED_PORT, 1, java.net.InetAddress.getLoopbackAddress());
        } catch (java.io.IOException alreadyUsed) {
            assertEquals(0, UiCommand.preferredPortIfFree());
            return;
        }
        try {
            assertEquals(0, UiCommand.preferredPortIfFree(), "쓰는 중이면 빈 포트를 고르게 0");
        } finally {
            other.close();
        }
        assertEquals(UiCommand.PREFERRED_PORT, UiCommand.preferredPortIfFree());
    }
}
