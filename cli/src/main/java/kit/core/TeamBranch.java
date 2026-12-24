package kit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 프로젝트 저장소의 팀 공유 브랜치 (kit-team). 서버 없이 팀원끼리 숫자·스크럼 한 줄을 주고받는 곳이다.
 * - 내 작업 폴더·브랜치·인덱스는 건드리지 않는다: 임시 인덱스와 git 내부 명령(hash-object, commit-tree)으로 커밋을 만들고 바로 푸시한다
 * - 받은 내용은 refs/kit/team 에 둔다 (로컬 브랜치를 만들지 않음)
 * - 팀원마다 자기 경로(…/<이름>.json)만 쓰므로, 푸시가 밀리면 최신을 받아 그 위에 다시 얹으면 된다
 */
public final class TeamBranch {

    public static final String BRANCH = "kit-team";
    static final String REF = "refs/kit/team";

    private final Path repo;

    public TeamBranch(Path repo) {
        this.repo = repo;
    }

    /** 원격의 kit-team 을 받는다. 원격에 아직 없으면 false */
    public boolean fetch() throws IOException {
        Out o = git(null, null, "fetch", "--quiet", "--no-tags", "origin", "+refs/heads/" + BRANCH + ":" + REF);
        return o.code == 0;
    }

    /** 받아 둔 kit-team 의 파일 내용. 없으면 null */
    public String read(String path) throws IOException {
        Out o = git(null, null, "show", REF + ":" + path);
        return o.code == 0 ? o.text : null;
    }

    /** 받아 둔 kit-team 에서 prefix 아래 파일 경로들 */
    public List<String> list(String prefix) throws IOException {
        Out o = git(null, null, "ls-tree", "-r", "-z", "--name-only", REF, "--", prefix);   // -z: 한글 경로를 따옴표·\353 으로 바꾸지 않음
        List<String> out = new ArrayList<String>();
        if (o.code != 0) {
            return out;
        }
        for (String l : o.text.split("\0")) {
            if (!l.trim().isEmpty()) {
                out.add(l.trim());
            }
        }
        return out;
    }

    /** files(경로 → 내용)를 kit-team 에 커밋해 푸시한다. 밀리면 최신을 받아 3번까지 다시 한다. 실패하면 이유를 담아 IOException */
    public void put(Map<String, String> files, String message) throws IOException {
        String last = "";
        for (int attempt = 0; attempt < 3; attempt++) {
            boolean exists = fetch();
            String commit = commit(files, message, exists);
            // --no-verify: 데이터 브랜치라 코드용 pre-push 훅(자동 리뷰, 린트)을 돌리지 않는다
            Out push = git(null, null, "push", "--quiet", "--no-verify", "origin", commit + ":refs/heads/" + BRANCH);
            if (push.code == 0) {
                git(null, null, "update-ref", REF, commit);
                return;
            }
            last = push.text.trim();
        }
        throw new IOException("kit-team 브랜치에 올리지 못했어요: " + last);
    }

    /** 푸시 없이 커밋만 만든다 (시험·미리보기용). 만든 커밋 번호 */
    String commit(Map<String, String> files, String message, boolean hasParent) throws IOException {
        Path index = Files.createTempFile("kit-team-index", "");
        try {
            Files.delete(index);   // git 이 새로 만들게
            String[] env = {"GIT_INDEX_FILE", index.toString()};
            if (git(null, null, "config", "user.email").text.trim().isEmpty()) {   // git 사용자 설정이 없는 PC: 키트 이름으로 커밋
                env = new String[]{"GIT_INDEX_FILE", index.toString(), "GIT_AUTHOR_NAME", "team-ai-kit", "GIT_AUTHOR_EMAIL", "kit@localhost",
                        "GIT_COMMITTER_NAME", "team-ai-kit", "GIT_COMMITTER_EMAIL", "kit@localhost"};
            }
            if (hasParent) {
                check(git(env, null, "read-tree", REF), "read-tree");
            }
            for (Map.Entry<String, String> f : files.entrySet()) {
                Out h = check(git(env, f.getValue(), "hash-object", "-w", "--stdin"), "hash-object");
                check(git(env, null, "update-index", "--add", "--cacheinfo", "100644," + h.text.trim() + "," + f.getKey()), "update-index");
            }
            String tree = check(git(env, null, "write-tree"), "write-tree").text.trim();
            List<String> args = new ArrayList<String>(Arrays.asList("commit-tree", tree, "-m", message));
            if (hasParent) {
                args.add("-p");
                args.add(REF);
            }
            return check(git(env, null, args.toArray(new String[0])), "commit-tree").text.trim();
        } finally {
            Files.deleteIfExists(index);
        }
    }

    /** 경로에 쓸 이름: 글자·숫자·한글·._- 만 남긴다 */
    public static String safe(String name) {
        String s = name == null ? "" : name.trim().replaceAll("[^\\w가-힣.-]+", "_");
        return s.isEmpty() ? "unknown" : s;
    }

    static final class Out {
        final int code;
        final String text;
        Out(int code, String text) { this.code = code; this.text = text; }
    }

    private static Out check(Out o, String what) throws IOException {
        if (o.code != 0) {
            throw new IOException("git " + what + " 실패: " + o.text.trim());
        }
        return o;
    }

    /** env: {이름, 값, …}. stdin 이 있으면 표준 입력으로 넣는다 */
    private Out git(String[] env, String stdin, String... args) throws IOException {
        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(repo.toString());
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        if (env != null) {
            for (int i = 0; i + 1 < env.length; i += 2) {
                pb.environment().put(env[i], env[i + 1]);
            }
        }
        Process p = pb.start();
        try (OutputStream in = p.getOutputStream()) {
            if (stdin != null) {
                in.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
        }
        String out = readAll(p.getInputStream());
        try {
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new Out(124, "git 시간 초과");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("git 실행이 중단됨", e);
        }
        return new Out(p.exitValue(), out);
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
