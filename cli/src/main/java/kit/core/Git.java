package kit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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

    /** 화면 새로고침마다 쓰는 읽기 전용 git 명령 결과. ref·설정 파일이 그대로인 동안만 지난 결과를 쓴다 */
    private static final Map<String, Object[]> READ_CACHE = new ConcurrentHashMap<String, Object[]>();
    private static final String[] REF_FILES = {
            "HEAD", "FETCH_HEAD", "ORIG_HEAD", "packed-refs", "config",
            "refs/tags", "refs/heads", "refs/remotes/origin", "refs/remotes/origin/HEAD"};

    static Result runCached(Path repo, String... args) throws IOException {
        Path git = repo.resolve(".git");
        if (!Files.isDirectory(git)) {
            return run(repo, args);
        }
        StringBuilder stamp = new StringBuilder();
        long newest = 0;
        for (String f : REF_FILES) {
            Path p = git.resolve(f);
            try {
                long t = Files.getLastModifiedTime(p).toMillis();
                newest = Math.max(newest, t);
                stamp.append(t).append('/').append(Files.size(p)).append(';');
            } catch (IOException missing) {
                stamp.append("-;");
            }
        }
        // 파일 시각은 OS에 따라 ms~1초 단위라, 방금 바뀐 저장소는 두 번 바뀐 것을 못 알아챌 수 있다
        boolean settled = System.currentTimeMillis() - newest > 2000;
        String key = repo.toAbsolutePath().normalize() + "\u0000" + String.join("\u0000", args);
        Object[] c = READ_CACHE.get(key);
        if (settled && c != null && c[0].equals(stamp.toString())) {
            return (Result) c[1];
        }
        Result r = run(repo, args);
        if (settled && r.code != 124) {
            READ_CACHE.put(key, new Object[] {stamp.toString(), r});
        }
        return r;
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

    /** v로 시작하는 태그 중 버전 순으로 가장 높고 롤백이 아닌 것 ({@link #latestTag(Path, List)}). 없으면 null. */
    public static String latestTag(Path repo) throws IOException {
        return latestTag(repo, null);
    }

    /** 최근 몇 개 태그만 롤백 여부를 본다. 그보다 오래된 태그는 이미 받은 사람이 많아 따지지 않는다 */
    static final int TAG_CHECK_WINDOW = 10;

    /**
     * 버전 순으로 가장 높은 v* 태그를 고르되, 아래 버전의 (롤백 아닌) 태그를 품지 않은 태그는 건너뛴다.
     * 여러 세션이 각자 배포하다 남의 변경이 빠진 폴더에서 태그를 붙이면, 그 태그를 받는 팀원에게는 기능이 사라지기 때문이다.
     * 건너뛴 태그는 skipped 에 담는다 (null 이면 담지 않음).
     */
    public static String latestTag(Path repo, List<String> skipped) throws IOException {
        Result r = runCached(repo, "tag", "-l", "v*", "--sort=-v:refname");
        if (!r.ok() || r.out.isEmpty()) {
            return null;
        }
        List<String> tags = new ArrayList<>();
        for (String t : r.out.split("\\R")) {
            if (!t.trim().isEmpty()) {
                tags.add(t.trim());
            }
        }
        int window = Math.min(tags.size(), TAG_CHECK_WINDOW);
        Map<Integer, Boolean> memo = new HashMap<>();
        for (int i = 0; i < window; i++) {
            if (releaseOk(repo, tags, i, window, memo)) {
                return tags.get(i);
            }
            if (skipped != null) {
                skipped.add(tags.get(i));
            }
        }
        return window < tags.size() ? tags.get(window) : tags.get(tags.size() - 1);
    }

    /** tags[i] 가 아래 버전 중 롤백이 아닌 태그를 모두 품는지. 품지 않은 태그가 있어도 그 태그가 롤백이면 괜찮다 */
    private static boolean releaseOk(Path repo, List<String> tags, int i, int window, Map<Integer, Boolean> memo) throws IOException {
        Boolean known = memo.get(i);
        if (known != null) {
            return known;
        }
        boolean ok = true;
        if (i < window - 1) {
            Result merged = runCached(repo, "tag", "-l", "v*", "--merged", tags.get(i));
            Set<String> inside = new HashSet<>();
            if (merged.ok()) {
                for (String t : merged.out.split("\\R")) {
                    inside.add(t.trim());
                }
            }
            for (int j = i + 1; j < window && ok; j++) {
                if (!inside.contains(tags.get(j)) && releaseOk(repo, tags, j, window, memo)) {
                    ok = false;
                }
            }
        }
        memo.put(i, ok);
        return ok;
    }

    /** 받아 둔 키트 저장소의 주소 (origin). 이 주소가 곧 "어느 팀·회사의 키트인지"다. 없으면 null. */
    public static String originUrl(Path repo) {
        try {
            Result r = runCached(repo, "remote", "get-url", "origin");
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
