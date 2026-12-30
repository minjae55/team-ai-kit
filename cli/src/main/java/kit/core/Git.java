package kit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 시스템 git 명령을 실행한다. 인증은 사용자의 git 설정(SSH 등)을 그대로 따른다. */
public final class Git {

    private Git() {}

    public static final class Result {
        public final int code;
        public final String out;
        Result(int code, String out) { this.code = code; this.out = out; }
        public boolean ok() { return code == 0; }
    }

    public static boolean available() {
        try {
            return run(null, "--version").ok();
        } catch (IOException e) {
            return false;
        }
    }

    public static Result run(Path dir, String... args) throws IOException {
        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        if (dir != null) {
            cmd.add("-C");
            cmd.add(dir.toString());
        }
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        Process p = pb.start();
        String out = readAll(p.getInputStream());
        try {
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new Result(124, "git 시간 초과: " + String.join(" ", args));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("git 실행이 중단됨", e);
        }
        return new Result(p.exitValue(), out.trim());
    }

    public static Result runOrThrow(Path dir, String... args) throws IOException {
        Result r = run(dir, args);
        if (!r.ok()) {
            throw new IOException("git " + String.join(" ", args) + " 실패: " + r.out);
        }
        return r;
    }

    public static boolean isRepo(Path dir) {
        return Files.isDirectory(dir.resolve(".git"));
    }

    /** v로 시작하는 태그 중 버전 순으로 가장 높은 것. 없으면 null. */
    public static String latestTag(Path repo) throws IOException {
        Result r = run(repo, "tag", "-l", "v*", "--sort=-v:refname");
        if (!r.ok() || r.out.isEmpty()) {
            return null;
        }
        return r.out.split("\\R")[0].trim();
    }

    /** 받아 둔 키트 저장소의 주소 (origin). 이 주소가 곧 "어느 팀·회사의 키트인지"다. 없으면 null. */
    public static String originUrl(Path repo) {
        try {
            Result r = run(repo, "remote", "get-url", "origin");
            return r.ok() && !r.out.isEmpty() ? r.out.trim() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** GitHub 저장소 주소를 웹 주소로 (git@github.com:o/r.git, https://github.com/o/r(.git) → https://github.com/o/r). GitHub가 아니면 null. */
    public static String githubWebUrl(String origin) {
        if (origin == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(?:git@github\\.com:|ssh://git@github\\.com/|https://(?:[^@/]+@)?github\\.com/)([\\w.-]+)/([\\w.-]+?)(?:\\.git)?/?$")
                .matcher(origin.trim());
        return m.matches() ? "https://github.com/" + m.group(1) + "/" + m.group(2) : null;
    }

    public static String shortCommit(Path repo) throws IOException {
        return runOrThrow(repo, "rev-parse", "--short", "HEAD").out;
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) != -1) {
            buf.write(b, 0, n);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * {@code git status --porcelain} 한 줄에서 파일 경로를 꺼낸다 (이름이 바뀐 것은 새 이름).
     * 출력 전체를 trim 하면 첫 줄의 상태 칸 앞 공백(" M a.txt")이 사라져 자리로 자르면 첫 글자가 잘리므로, 상태 칸을 모양으로 떼어 낸다.
     */
    public static String porcelainPath(String line) {
        if (line == null) {
            return "";
        }
        String f = line.replaceFirst("^[ MTADRCU?!]{1,2} ", "").trim();
        return f.contains(" -> ") ? f.substring(f.indexOf(" -> ") + 4) : f;
    }
}
