package kit.core;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * kit 명령 자체(~/.kit/bin/kit.jar)를 키트 레포의 현재 버전으로 교체한다.
 * 레포에 빌드된 jar(dist/kit.jar, 배포 때 tools/release.sh가 넣음)가 있으면 복사만 하고, 없으면 소스에서 빌드한다.
 * install.sh로 설치한 경우(~/.kit/bin/kit.jar가 있을 때)만 동작한다.
 */
public final class SelfUpdate {

    private SelfUpdate() {}

    public static boolean installedByScript(KitEnv env) {
        return Files.exists(env.kitDir().resolve("bin").resolve("kit.jar"));
    }

    /** 지금 바로 빌드하고 교체한다 (수동 kit sync). 성공하면 null, 실패하면 이유 */
    public static String now(KitEnv env) {
        try {
            Path cli = env.repoDir().resolve("cli");
            Path dist = distJar(env);
            if (Files.isRegularFile(dist)) {
                String bad = verifyDist(env);
                if (bad != null) {
                    return bad;
                }
                install(dist, cli, env.kitDir().resolve("bin"));
                return null;
            }
            ProcessBuilder pb = new ProcessBuilder("sh", "gradlew", "--quiet", "fatJar").directory(cli.toFile())
                    .redirectErrorStream(true).redirectOutput(env.kitDir().resolve("self-update.log").toFile());
            Process p = pb.start();
            if (!p.waitFor(10, TimeUnit.MINUTES) || p.exitValue() != 0) {
                return "빌드 실패 (자세한 내용: ~/.kit/self-update.log)";
            }
            Path jar = newestJar(cli.resolve("build").resolve("libs"));
            if (jar == null) {
                return "빌드 결과 jar를 찾지 못함";
            }
            install(jar, cli, env.kitDir().resolve("bin"));
            return null;
        } catch (IOException e) {
            return e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "중단됨";
        }
    }

    /**
     * 뒤에서 빌드·교체를 시작하고 바로 돌아온다 (자동 업데이트 훅). 세션 시작을 막지 않기 위해서다.
     * 빌드에 1~2분 걸릴 수 있어서, 교체된 kit은 다음 실행부터 적용된다.
     */
    public static void background(KitEnv env) throws IOException {
        if (Files.isRegularFile(distJar(env))) {  // 복사만 하면 되니 바로 끝난다
            String err = now(env);
            if (err != null) {
                throw new IOException(err);
            }
            return;
        }
        Path cli = env.repoDir().resolve("cli");
        Path bin = env.kitDir().resolve("bin");
        String script = "cd " + q(cli) + " && sh gradlew --quiet fatJar"
                + " && jar=$(ls build/libs/kit-*-all.jar | sort -V | tail -1)"
                + " && cp \"$jar\" " + q(bin.resolve("kit.jar.tmp"))
                + " && mv -f " + q(bin.resolve("kit.jar.tmp")) + " " + q(bin.resolve("kit.jar"))
                + " && cp kit " + q(bin.resolve("kit")) + " && chmod +x " + q(bin.resolve("kit"));
        new ProcessBuilder("sh", "-c", "nohup sh -c " + q(script) + " > " + q(env.kitDir().resolve("self-update.log")) + " 2>&1 &")
                .redirectErrorStream(true).redirectOutput(new File("/dev/null")).start();
    }

    /**
     * 방금 바꾼 새 kit 으로 지침·스킬을 한 번 더 연결한다. 이번 업데이트는 옛 kit 이 실행해서
     * 새 버전에서 생긴 연결(예: 지침 모드 파일)이 다음 업데이트까지 빠져 있기 때문이다.
     * 새 kit 은 버전이 같으니 다시 자기 업데이트를 하지 않는다. 실패해도 다음 업데이트 때 연결된다.
     */
    public static boolean relink(KitEnv env) {
        Path jar = env.kitDir().resolve("bin").resolve("kit.jar");
        if (WindowsShortcut.isWindows() || !Files.isRegularFile(jar)) {
            return false;
        }
        try {
            String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
            Process p = new ProcessBuilder(java, "-jar", jar.toString(), "--home", env.home().toString(), "sync", "--quiet")
                    .redirectErrorStream(true).redirectOutput(env.kitDir().resolve("relink.log").toFile()).start();
            return p.waitFor(2, TimeUnit.MINUTES) && p.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** jar 안의 Implementation-Version (없거나 못 읽으면 null) */
    public static String jarVersion(Path jar) {
        if (!Files.isRegularFile(jar)) {
            return null;
        }
        try (java.util.jar.JarFile j = new java.util.jar.JarFile(jar.toFile())) {
            java.util.jar.Manifest m = j.getManifest();
            return m == null ? null : m.getMainAttributes().getValue("Implementation-Version");
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 설치된 kit 실행 파일이 받아 둔 저장소의 dist/kit.jar보다 오래됐는지.
     * 교체가 한 번 실패하면 설치 기록만 새 버전이 되고 kit은 옛 버전에 머물 수 있어서, sync 때마다 이걸로 다시 맞춘다.
     * Windows에서 교체 대기 중(kit.jar.new가 같은 버전)이면 오래된 것으로 보지 않는다.
     */
    public static boolean outdated(KitEnv env) {
        if (!installedByScript(env)) {
            return false;
        }
        String want = jarVersion(distJar(env));
        if (want == null) {
            return false;
        }
        Path bin = env.kitDir().resolve("bin");
        return !want.equals(jarVersion(bin.resolve("kit.jar"))) && !want.equals(jarVersion(bin.resolve("kit.jar.new")));
    }

    /**
     * 받아 둔 dist/kit.jar 가 배포 때 기록한 지문(dist/kit.jar.sha256)과 같은지. 같거나 기록이 없으면 null, 다르면 이유.
     * 깨진 파일이나 jar만 바꿔치기한 경우를 막는다. 저장소 자체가 털린 경우는 막지 못한다(지문도 같이 바뀌므로).
     */
    public static String verifyDist(KitEnv env) {
        Path sum = env.repoDir().resolve("dist").resolve("kit.jar.sha256");
        if (!Files.isRegularFile(sum)) {
            return null;
        }
        try {
            String want = new String(Files.readAllBytes(sum), java.nio.charset.StandardCharsets.UTF_8).trim().split("\\s+")[0].toLowerCase();
            String got = sha256(distJar(env));
            return want.equals(got) ? null : "dist/kit.jar 지문이 배포 기록과 달라 kit을 바꾸지 않았습니다 (키트 관리자에게 알려 주세요)";
        } catch (IOException e) {
            return "dist/kit.jar 지문을 확인하지 못했습니다: " + e.getMessage();
        }
    }

    static String sha256(Path file) throws IOException {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            try (java.io.InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    public static Path distJar(KitEnv env) {
        return env.repoDir().resolve("dist").resolve("kit.jar");
    }

    private static void install(Path jar, Path cli, Path bin) throws IOException {
        Files.createDirectories(bin);
        if (WindowsShortcut.isWindows()) {
            installWindows(jar, cli, bin);
            return;
        }
        Path tmp = bin.resolve("kit.jar.tmp");
        Files.copy(jar, tmp, StandardCopyOption.REPLACE_EXISTING);
        Files.move(tmp, bin.resolve("kit.jar"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Files.copy(cli.resolve("kit"), bin.resolve("kit"), StandardCopyOption.REPLACE_EXISTING);
        bin.resolve("kit").toFile().setExecutable(true);
    }

    /**
     * Windows는 실행 중인 kit.jar 를 잠가서 덮어쓸 수 없다. 새 jar를 kit.jar.new 로 두고,
     * 바꿀 수 없으면 이 프로세스가 끝난 뒤 몇 초 있다가 바꾸는 작업을 따로 띄운다 (다음 kit 실행 때도 남아 있으면 다시 시도).
     */
    private static void installWindows(Path jar, Path cli, Path bin) throws IOException {
        Path next = bin.resolve("kit.jar.new");
        try {
            Files.copy(jar, next, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException busy) {
            throw new IOException("kit.jar.new를 쓸 수 없습니다 (켜져 있는 kit 화면이 쓰는 중일 수 있음). kit 화면을 모두 끄고 다시 kit sync 하세요");
        }
        try {
            Files.move(next, bin.resolve("kit.jar"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException locked) {
            deferredSwap(bin);
        }
        Files.copy(cli.resolve("kit"), bin.resolve("kit"), StandardCopyOption.REPLACE_EXISTING);
    }

    /** kit.jar.new 가 있으면, 잠시 뒤(지금 kit 이 끝난 뒤) kit.jar 로 바꾸는 cmd 작업을 띄운다 */
    public static void deferredSwap(Path bin) {
        Path next = bin.resolve("kit.jar.new");
        if (!WindowsShortcut.isWindows() || !Files.exists(next)) {
            return;
        }
        String cmd = "ping -n 4 127.0.0.1 >nul & move /y \"" + next + "\" \"" + bin.resolve("kit.jar") + "\" >nul";
        try {
            new ProcessBuilder("cmd", "/c", cmd).redirectErrorStream(true).redirectOutput(new File("NUL")).start();
        } catch (IOException ignored) {
            // 다음 실행 때 다시 시도
        }
    }

    private static String q(Object s) {
        return "'" + s.toString().replace("'", "'\\''") + "'";
    }

    private static Path newestJar(Path libs) throws IOException {
        List<Path> jars = new ArrayList<Path>();
        if (!Files.isDirectory(libs)) {
            return null;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(libs, "kit-*-all.jar")) {
            for (Path p : ds) {
                jars.add(p);
            }
        }
        if (jars.isEmpty()) {
            return null;
        }
        jars.sort((a, b) -> Long.compare(a.toFile().lastModified(), b.toFile().lastModified()));
        return jars.get(jars.size() - 1);
    }
}
