package kit.core;

import kit.adapter.ToolAdapter;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 설치·제거 로직. 원칙: lock 파일에 적힌 것(키트가 만든 것)만 만들고 고치고 지운다.
 * 같은 이름의 개인 스킬이 이미 있으면 덮어쓰지 않고 경고만 한다.
 */
public final class Installer {

    public interface Out {
        void info(String msg);
        void warn(String msg);
    }

    private final KitEnv env;
    private final Out out;
    private final boolean dryRun;

    public Installer(KitEnv env, Out out, boolean dryRun) {
        this.env = env;
        this.out = out;
        this.dryRun = dryRun;
    }

    /** 키트 레포를 받거나 갱신하고, 지정 버전(없으면 최신 v* 태그)으로 맞춘다. 맞춘 버전 이름을 돌려준다. */
    public String prepareRepo(String version) throws IOException {
        Path repo = env.repoDir();
        if (!Git.isRepo(repo)) {
            out.info("키트 받기: " + env.repoUrl() + " → " + repo);
            if (dryRun) {
                return version != null ? version : "(받은 뒤 최신 태그)";
            }
            Files.createDirectories(env.kitDir());
            Git.runOrThrow(null, "clone", "--quiet", env.repoUrl(), repo.toString());
        } else {
            Git.Result f = Git.run(repo, "fetch", "--tags", "--quiet", "origin");
            if (!f.ok()) {
                out.warn("키트 갱신 실패, 받아 둔 버전으로 진행합니다: " + f.out);
            }
        }
        java.util.List<String> skipped = new java.util.ArrayList<>();
        String target = version != null ? version : Git.latestTag(repo, skipped);
        if (!skipped.isEmpty()) {
            out.warn("이전 버전의 변경이 빠진 태그라 건너뜁니다: " + String.join(", ", skipped) + " (" + target + " 을 씁니다)");
        }
        if (dryRun) {
            return target != null ? target : "untagged";
        }
        if (target == null) {
            out.warn("버전 태그가 없어 기본 브랜치의 최신 커밋을 씁니다");
            Git.runOrThrow(repo, "checkout", "--quiet", "--detach", "origin/HEAD");
            return "untagged";
        }
        Git.runOrThrow(repo, "checkout", "--quiet", target);
        return target;
    }

    /** 팀 저장소(두 번째 출처)를 받거나 기본 브랜치 최신으로 맞춘다. 팀 저장소가 없으면 null, 있으면 짧은 커밋 */
    public String prepareTeamRepo(String url) throws IOException {
        return prepareTeamRepo(url, env.teamRepoDir());
    }

    /** 팀 저장소를 repo 폴더에 받거나 기본 브랜치 최신으로 맞춘다 (함께 연결한 다른 팀은 ~/.kit/teams/ 아래) */
    public String prepareTeamRepo(String url, Path repo) throws IOException {
        if (url == null || url.trim().isEmpty()) {
            return null;
        }
        if (!Git.isRepo(repo)) {
            out.info("팀 저장소 받기: " + url + " → " + repo);
            if (dryRun) {
                return "(받은 뒤 최신)";
            }
            Files.createDirectories(repo.getParent());
            Git.runOrThrow(null, "clone", "--quiet", url, repo.toString());
        } else {
            Git.Result f = Git.run(repo, "fetch", "--quiet", "origin");
            if (!f.ok()) {
                out.warn("팀 저장소 갱신 실패, 받아 둔 버전으로 진행합니다: " + f.out);
            }
        }
        if (!dryRun) {
            // 팀 스킬은 버전 태그 없이 기본 브랜치(브랜치 보호로 승인된 것)를 따라간다
            Git.runOrThrow(repo, "checkout", "--quiet", "--detach", "origin/HEAD");
        }
        return Git.shortCommit(repo);
    }

    /** 키트 레포와 팀 저장소에 있는 스킬 이름 (SKILL.md가 있는 폴더, 이름이 같으면 하나) */
    public List<String> repoSkills() throws IOException {
        Set<String> names = new java.util.TreeSet<String>(skillNames(env.skillsSource()));
        names.addAll(teamSkills());
        return new ArrayList<String>(names);
    }

    /** 연결한 팀 저장소 모두의 스킬 이름 (이름이 같으면 하나) */
    public List<String> teamSkills() throws IOException {
        Set<String> names = new java.util.TreeSet<String>(skillNames(env.teamSkillsSource()));
        for (Path d : env.teamDirs()) {
            names.addAll(skillNames(KitEnv.skillsSourceOf(d)));
        }
        return new ArrayList<String>(names);
    }

    public static List<String> skillNames(Path src) throws IOException {
        List<String> names = new ArrayList<String>();
        if (!Files.isDirectory(src)) {
            return names;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(src)) {
            for (Path p : ds) {
                if (Files.isRegularFile(p.resolve("SKILL.md"))) {
                    names.add(p.getFileName().toString());
                }
            }
        }
        Collections.sort(names);
        return names;
    }

    public void installTool(ToolAdapter tool, LockFile lock, boolean copy) throws IOException {
        LockFile.ToolState st = lock.tool(tool.id());
        Set<String> managed = new HashSet<String>(st.skills);
        List<String> want = repoSkills();
        want.removeAll(lock.disabled);
        List<String> nowManaged = new ArrayList<String>();
        Path dir = tool.skillsDir(env);
        String mode = copy ? "copy" : "link";

        for (String name : want) {
            Path target = dir.resolve(name);
            Path src = env.skillSource(name);
            boolean exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
            if (exists && !managed.contains(name) && !copy && isLinkTo(target, src)) {
                nowManaged.add(name);   // 키트 저장소를 가리키는 링크는 키트 것 (기록만 빠진 경우: 예전에 sync 가 동시에 돌아 기록이 덮어써짐)
                continue;
            }
            if (exists && !managed.contains(name)) {
                out.warn(tool.displayName() + ": " + target + " 이(가) 이미 있어 건드리지 않습니다 (개인 스킬 보호)");
                continue;
            }
            if (exists) {
                if (!copy && isLinkTo(target, src) || copy && sameTree(src, target)) {
                    nowManaged.add(name);   // 이미 같으면 다시 깔지 않는다 (sync 출력이 바뀐 것만 보이게)
                    continue;
                }
                if (!deleteManaged(target, lock.mode)) {
                    continue;
                }
            }
            out.info(tool.displayName() + ": 스킬 " + (copy ? "복사" : "링크") + " " + name + " → " + target);
            if (!dryRun) {
                Files.createDirectories(dir);
                if (copy) {
                    copyTree(src, target);
                } else {
                    try {
                        Files.createSymbolicLink(target, src);
                    } catch (IOException | UnsupportedOperationException e) {
                        // Windows는 관리자 권한이나 개발자 모드가 없으면 링크를 못 만든다 → 복사로 대신 (sync 때마다 다시 복사돼 최신 유지)
                        out.warn("링크를 만들 수 없어 복사로 설치: " + name + " (" + e.getClass().getSimpleName() + ")");
                        copyTree(src, target);
                        mode = "copy";   // 다음 sync 부터 복사 방식으로 갱신 (링크 방식이면 복사본을 개인 스킬로 보고 안 건드림)
                    }
                }
            }
            nowManaged.add(name);
        }

        for (String name : managed) {
            if (!want.contains(name)) {
                Path target = dir.resolve(name);
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    out.info(tool.displayName() + ": " + (lock.disabled.contains(name) ? "꺼 둔 스킬 제거 " : "키트에서 빠진 스킬 제거 ") + name);
                    deleteManaged(target, lock.mode);
                }
            }
        }
        st.skills = nowManaged;

        Path cf = tool.contextFile(env);
        boolean existed = Files.exists(cf);
        if (dryRun) {
            out.info(tool.displayName() + ": 공통 지식 연결 예정 → " + cf + " (관리 구역)");
        } else {
            boolean changed = ManagedBlock.upsert(cf, tool.contextBody(env));
            if (changed) {
                out.info(tool.displayName() + ": 공통 지식 연결 → " + cf + " (관리 구역)");
            }
            if (!existed) {
                st.contextFileCreated = true;
            }
        }
        st.contextFile = cf.toString();
        lock.mode = mode;
    }

    public void uninstallTool(String toolId, ToolAdapter tool, LockFile lock) throws IOException {
        LockFile.ToolState st = lock.tools.get(toolId);
        if (st == null) {
            return;
        }
        String name = tool != null ? tool.displayName() : toolId;
        if (tool != null) {
            for (String skill : st.skills) {
                Path target = tool.skillsDir(env).resolve(skill);
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    out.info(name + ": 스킬 제거 " + target);
                    deleteManaged(target, lock.mode);
                }
            }
            Path dir = tool.skillsDir(env);
            if (!dryRun && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                try (java.util.stream.Stream<Path> left = Files.list(dir)) {
                    if (!left.findAny().isPresent()) {
                        Files.delete(dir);   // 키트 스킬만 있던 빈 폴더는 남기지 않는다 (다른 게 있으면 그대로)
                    }
                }
            }
        }
        if (st.contextFile != null) {
            Path cf = env.home().getFileSystem().getPath(st.contextFile);
            if (ManagedBlock.has(cf)) {
                out.info(name + ": 공통 지식 연결 해제 " + cf);
                if (!dryRun) {
                    ManagedBlock.remove(cf, st.contextFileCreated);
                }
            }
        }
    }

    /** 키트가 만든 것만 지운다. 링크 모드인데 링크가 아니면(누군가 바꿈) 지우지 않는다. */
    private boolean deleteManaged(Path target, String mode) throws IOException {
        if (Files.isSymbolicLink(target)) {
            if (!dryRun) {
                Files.delete(target);
            }
            return true;
        }
        if ("copy".equals(mode) && Files.isDirectory(target)) {
            if (!dryRun) {
                deleteTree(target);
            }
            return true;
        }
        out.warn(target + " 은(는) 키트가 만든 링크가 아니라서 지우지 않습니다");
        return false;
    }

    private static boolean isLinkTo(Path link, Path src) throws IOException {
        if (!Files.isSymbolicLink(link)) {
            return false;
        }
        Path dest = Files.readSymbolicLink(link);
        return dest.toAbsolutePath().normalize().equals(src.toAbsolutePath().normalize());
    }

    public static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> paths;
        try (Stream<Path> s = Files.walk(root)) {
            paths = new ArrayList<Path>();
            s.sorted(Comparator.reverseOrder()).forEach(paths::add);
        }
        for (Path p : paths) {
            try {
                Files.delete(p);
            } catch (java.nio.file.AccessDeniedException e) {
                // Windows는 읽기 전용 파일(git 객체 등)을 지우지 못한다. 속성을 풀고 다시 지운다
                if (Files.getFileStore(p).supportsFileAttributeView("dos")) {
                    Files.setAttribute(p, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS);
                    Files.delete(p);
                } else {
                    throw e;
                }
            }
        }
    }

    /** 복사본이 원본과 파일 목록·내용까지 같은지 */
    static boolean sameTree(Path src, Path dst) throws IOException {
        if (!Files.isDirectory(src) || !Files.isDirectory(dst, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        List<String> a = new ArrayList<String>(), b = new ArrayList<String>();
        try (Stream<Path> s = Files.walk(src)) {
            s.filter(Files::isRegularFile).forEach(p -> a.add(src.relativize(p).toString()));
        }
        try (Stream<Path> s = Files.walk(dst)) {
            s.filter(Files::isRegularFile).forEach(p -> b.add(dst.relativize(p).toString()));
        }
        java.util.Collections.sort(a);
        java.util.Collections.sort(b);
        if (!a.equals(b)) {
            return false;
        }
        for (String f : a) {
            if (!java.util.Arrays.equals(Files.readAllBytes(src.resolve(f)), Files.readAllBytes(dst.resolve(f)))) {
                return false;
            }
        }
        return true;
    }

    private static void copyTree(Path src, Path dst) throws IOException {
        List<Path> paths = new ArrayList<Path>();
        try (Stream<Path> s = Files.walk(src)) {
            s.forEach(paths::add);
        }
        for (Path p : paths) {
            Path to = dst.resolve(src.relativize(p).toString());
            if (Files.isDirectory(p)) {
                Files.createDirectories(to);
            } else {
                Files.copy(p, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }
}
