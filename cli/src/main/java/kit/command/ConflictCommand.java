package kit.command;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * 작업 충돌 감지: 내가 바꾸는 파일을 팀원도 다른 브랜치에서 바꾸고 있는지 git 만으로 본다 (서버 없음).
 * - 내 파일: 기본 브랜치와 갈라진 뒤 이 브랜치의 커밋 + 커밋 안 한 변경
 * - 팀원 파일: 최근 14일 안에 커밋된 원격 브랜치마다 기본 브랜치와 갈라진 뒤 바뀐 파일 (내 브랜치·내 커밋 브랜치는 뺌)
 * - --auto: 세션을 열 때(SessionStart). 마지막 fetch 가 10분보다 오래됐으면 조용히 fetch 하고, 겹칠 때만 한 줄 출력
 */
@Command(name = "conflicts", description = "작업 충돌 감지: 내가 바꾸는 파일을 팀원도 다른 브랜치에서 바꾸고 있는지 본다")
public class ConflictCommand extends Common implements Callable<Integer> {

    static final long RECENT_DAYS = 14;

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    @Option(names = "--auto", hidden = true, description = "SessionStart 훅: 겹칠 때만 조용히 한 줄")
    boolean auto;

    @Option(names = "--no-fetch", description = "원격을 새로 받지 않고 지금 있는 정보로만 본다")
    boolean noFetch;

    @Override
    public Integer call() throws Exception {
        if (auto && System.getenv("KIT_EVAL_FIXTURES") != null) {
            return 0;
        }
        Path dir = ReviewCommand.repoRoot(Paths.get(project != null ? project : ".").toAbsolutePath().normalize());
        if (dir == null) {
            if (!auto) {
                stdout.println("git 저장소가 아니에요");
            }
            return auto ? 0 : 1;
        }
        if (ReviewCommand.git(dir, "remote").isEmpty()) {
            if (!auto) {
                stdout.println("원격 저장소(origin)가 없어 팀원 브랜치를 볼 수 없어요");
            }
            return 0;
        }
        if (!noFetch && fetchIsOld(dir, auto ? 10 : 0)) {
            ReviewCommand.git(dir, "fetch", "--quiet", "--no-tags", "--prune", "origin");
        }
        String base = baseRef(dir);
        if (base == null) {
            if (!auto) {
                stdout.println("기본 브랜치(origin/main 등)를 찾지 못했어요");
            }
            return 0;
        }
        Set<String> mine = myFiles(dir, base);
        if (mine.isEmpty()) {
            if (!auto) {
                stdout.println("아직 바꾼 파일이 없어요 (기본 브랜치 " + base + " 와 같음)");
            }
            return 0;
        }
        List<String> hits = overlaps(dir, base, mine);
        if (hits.isEmpty()) {
            if (!auto) {
                stdout.println("겹치는 작업 없음: 내가 바꾸는 파일 " + mine.size() + "개를 최근 " + RECENT_DAYS + "일 팀원 브랜치와 비교했어요");
            }
            return 0;
        }
        record(env(), dir, hits.size());
        stdout.println("[팀 AI 키트] 작업 충돌 주의: " + String.join(" · ", hits)
                + " — 같은 파일을 고치기 전에 그 팀원과 먼저 이야기하거나 그 브랜치를 받아 보세요");
        return 0;
    }

    /** 팀 효과 리포트용: 충돌 경고를 낸 때·저장소·파일 수 (~/.kit/conflicts.log, 이 PC에만). 실패해도 넘어간다 */
    static void record(kit.core.KitEnv env, Path dir, int files) {
        try {
            Path log = env.kitDir().resolve("conflicts.log");
            Files.createDirectories(log.getParent());
            Files.write(log, (new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date()) + "\t" + dir.getFileName() + "\t" + files + "\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException | RuntimeException ignored) {
            // 기록 실패는 알림을 막지 않는다
        }
    }

    static boolean fetchIsOld(Path dir, int minutes) throws java.io.IOException {
        String gitDir = ReviewCommand.git(dir, "rev-parse", "--git-common-dir");
        Path head = (Paths.get(gitDir).isAbsolute() ? Paths.get(gitDir) : dir.resolve(gitDir)).resolve("FETCH_HEAD");
        return !Files.exists(head) || System.currentTimeMillis() - Files.getLastModifiedTime(head).toMillis() > minutes * 60_000L;
    }

    static String baseRef(Path dir) throws java.io.IOException {
        String h = ReviewCommand.git(dir, "symbolic-ref", "--quiet", "--short", "refs/remotes/origin/HEAD");
        if (!h.isEmpty()) {
            return h;
        }
        for (String b : new String[]{"origin/main", "origin/master", "origin/develop"}) {
            if (!ReviewCommand.git(dir, "rev-parse", "--verify", "--quiet", b).isEmpty()) {
                return b;
            }
        }
        return null;
    }

    static Set<String> myFiles(Path dir, String base) throws java.io.IOException {
        Set<String> out = new LinkedHashSet<String>();
        String mb = ReviewCommand.git(dir, "merge-base", base, "HEAD");
        if (!mb.isEmpty()) {
            lines(ReviewCommand.git(dir, "diff", "--name-only", mb, "HEAD"), out);
        }
        lines(ReviewCommand.git(dir, "diff", "--name-only", "HEAD"), out);   // 커밋 안 한 변경
        for (String l : ReviewCommand.git(dir, "status", "--porcelain", "--untracked-files=no").split("\n")) {
            if (l.length() > 3) {
                String f = l.substring(3);
                out.add(f.contains(" -> ") ? f.substring(f.indexOf(" -> ") + 4) : f);
            }
        }
        return out;
    }

    /** 겹친 파일마다 "`파일` — 이름(브랜치, n시간 전)" (최대 5개) */
    static List<String> overlaps(Path dir, String base, Set<String> mine) throws java.io.IOException {
        String me = ReviewCommand.git(dir, "config", "user.email");
        String current = ReviewCommand.git(dir, "rev-parse", "--abbrev-ref", "HEAD");
        String upstream = ReviewCommand.git(dir, "rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{u}");
        long now = System.currentTimeMillis() / 1000;
        Map<String, List<String>> byFile = new LinkedHashMap<String, List<String>>();
        String refs = ReviewCommand.git(dir, "for-each-ref", "refs/remotes/origin",
                "--format=%(refname:short)\t%(committerdate:unix)\t%(authorname)\t%(authoremail)");
        for (String l : refs.split("\n")) {
            String[] f = l.split("\t");
            if (f.length < 4) {
                continue;
            }
            String br = f[0];
            long when = Long.parseLong(f[1].trim().isEmpty() ? "0" : f[1].trim());
            if (br.equals("origin") || br.equals("origin/HEAD") || br.equals("origin/" + kit.core.TeamBranch.BRANCH) || br.equals(base) || br.equals(upstream) || br.equals("origin/" + current)
                    || now - when > RECENT_DAYS * 86400 || (!me.isEmpty() && f[3].contains(me))) {
                continue;
            }
            String mb = ReviewCommand.git(dir, "merge-base", base, br);
            if (mb.isEmpty()) {
                continue;
            }
            Set<String> theirs = new LinkedHashSet<String>();
            lines(ReviewCommand.git(dir, "diff", "--name-only", mb, br), theirs);
            for (String file : theirs) {
                if (mine.contains(file)) {
                    List<String> who = byFile.containsKey(file) ? byFile.get(file) : new ArrayList<String>();
                    who.add(f[2] + "(" + br.substring("origin/".length()) + ", " + ago(now - when) + ")");
                    byFile.put(file, who);
                }
            }
        }
        kit.core.Owners owners = kit.core.Owners.read(dir);
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, List<String>> e : byFile.entrySet()) {
            if (out.size() >= 5) {
                out.add("외 " + (byFile.size() - 5) + "개");
                break;
            }
            String file = e.getKey();
            String owner = owners.of(file);
            out.add("`" + file.substring(file.lastIndexOf('/') + 1) + "` " + String.join(", ", e.getValue()) + "도 수정 중"
                    + (owner == null ? "" : " (담당: " + owner + ")"));
        }
        return out;
    }

    static String ago(long sec) {
        if (sec < 3600) {
            return Math.max(1, sec / 60) + "분 전";
        }
        if (sec < 86400) {
            return sec / 3600 + "시간 전";
        }
        return sec / 86400 + "일 전";
    }

    private static void lines(String text, Set<String> out) {
        for (String l : text.split("\n")) {
            if (!l.trim().isEmpty()) {
                out.add(l.trim());
            }
        }
    }
}
