package kit.command;

import java.util.concurrent.CountDownLatch;

/** 테스트에서 kit watch 를 띄웠다가 내리기 위한 연결점 */
public final class WatchCommandTestHook {
    private WatchCommandTestHook() {}

    public static void prepare() {
        WatchCommand.startedForTest = new CountDownLatch(1);
    }

    public static void stop() {
        if (WatchCommand.serverForTest != null) {
            WatchCommand.serverForTest.stop(0);
        }
        WatchCommand.startedForTest = null;
        WatchCommand.serverForTest = null;
    }

    public static boolean watchable(java.nio.file.Path p) throws java.io.IOException {
        return WatchCommand.watchable(p);
    }

    public static java.nio.channels.FileLock lock(kit.core.KitEnv env, java.nio.file.Path p) throws java.io.IOException {
        return WatchCommand.lock(env, p);
    }

    public static String summary(String r) {
        return kit.core.AlertWatch.summary(r);
    }
}
