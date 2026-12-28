package kit;

import picocli.CommandLine;

public final class Main {

    private Main() {}

    public static void main(String[] args) {
        java.nio.file.Path bin = kit.core.KitEnv.resolve(null, null).kitDir().resolve("bin");
        java.nio.file.Path next = bin.resolve("kit.jar.new");
        // Windows: 실행 중인 kit.jar 는 잠겨서 업데이트 때 못 바꿨다 → 받아 둔 새 버전으로 대신 실행하고, 끝나면 교체를 다시 시도
        if (kit.core.WindowsShortcut.isWindows() && java.nio.file.Files.exists(next) && System.getProperty("kit.delegated") == null) {
            try {
                java.util.List<String> cmd = new java.util.ArrayList<String>();
                cmd.add(java.nio.file.Paths.get(System.getProperty("java.home"), "bin", "java").toString());
                cmd.add("-Dkit.delegated=1");
                cmd.add("-jar");
                cmd.add(next.toString());
                cmd.addAll(java.util.Arrays.asList(args));
                int code = new ProcessBuilder(cmd).inheritIO().start().waitFor();
                kit.core.SelfUpdate.deferredSwap(bin);
                System.exit(code);
            } catch (Exception e) {
                // 새 버전 실행에 실패하면 지금 버전으로 계속
            }
        }
        if (System.getProperty("kit.delegated") == null) {
            kit.core.SelfUpdate.deferredSwap(bin);
        }
        System.exit(run(args));
    }

    /** 권한 거부(AccessDenied, "Operation not permitted")로 실패했으면 그 파일 경로, 아니면 null */
    static String deniedPath(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof java.nio.file.AccessDeniedException
                    || (t instanceof java.nio.file.FileSystemException && String.valueOf(t.getMessage()).contains("Operation not permitted"))) {
                String f = ((java.nio.file.FileSystemException) t).getFile();
                return f != null ? f : String.valueOf(t.getMessage());
            }
        }
        return null;
    }

    public static int run(String... args) {
        KitCommand root = new KitCommand();
        return new CommandLine(root).setExecutionExceptionHandler((ex, cl, parsed) -> {
            String denied = deniedPath(ex);
            if (denied != null) {
                // AI 도구의 샌드박스가 홈 폴더 쓰기를 막은 경우가 대부분이다. 키트 버그가 아니라서 제출을 권하지 않는다
                System.out.println("[오류] 파일에 쓰지 못했어요 (권한 거부): " + denied);
                System.out.println("  AI 도구의 샌드박스(실행 제한)가 막은 경우가 많아요. AI에게 이 명령을 샌드박스 밖에서 실행하도록 허용하거나, 터미널에서 직접 실행하세요: kit " + String.join(" ", args));
                return 1;
            }
            // 예상하지 못한 오류: 기록을 남기고, 제출하는 방법을 알려 준다 (kit bug 가 이 기록을 담아 올린다)
            System.out.println("[오류] kit이 예상하지 못한 문제로 멈췄어요: " + ex);
            try {
                java.nio.file.Path dir = kit.core.KitEnv.resolve(root.home, root.repo).kitDir();
                java.nio.file.Files.createDirectories(dir);
                java.io.StringWriter sw = new java.io.StringWriter();
                ex.printStackTrace(new java.io.PrintWriter(sw));
                String v = Main.class.getPackage().getImplementationVersion();
                String text = "명령: kit " + String.join(" ", args) + "\n버전: " + (v == null ? "개발 빌드" : v) + "\n\n" + sw;
                java.nio.file.Files.write(dir.resolve("last-error.txt"), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                // 기록을 못 남겨도 안내는 한다
            }
            System.out.println("  키트 관리자에게 알리려면 AI에게 \"키트 오류 제출해줘\"라고 하거나: kit bug --what \"kit " + String.join(" ", args) + " 실행\"");
            return 1;
        }).execute(args);
    }
}
