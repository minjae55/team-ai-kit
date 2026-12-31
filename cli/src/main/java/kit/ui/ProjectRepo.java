package kit.ui;

import kit.core.Git;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * GitHub 주소 하나로 프로젝트를 연결한다: 이 PC에 이미 받아 둔 폴더가 있으면 그걸 쓰고,
 * 없으면 키트가 관리하는 폴더(~/.kit/projects/조직/저장소)에 받는다. 사람이 폴더를 찾지 않게 하려는 것
 */
public final class ProjectRepo {

    /** 흔히 저장소를 받아 두는 곳 (홈 기준). 한 단계 아래 폴더만 본다 */
    static final String[] ROOTS = {"IdeaProjects", "projects", "Projects", "workspace", "dev", "src", "code", "git", "repos",
            "source/repos", "Documents/GitHub", "Desktop"};

    private final KitEnv env;

    public ProjectRepo(KitEnv env) {
        this.env = env;
    }

    /** owner/name. GitHub 주소가 아니면 IllegalArgumentException */
    public static String requireFullName(String url) {
        String full = TeamSetup.fullName(url);
        if (full == null) {
            throw new IllegalArgumentException("GitHub 저장소 주소를 확인해 주세요 (예: https://github.com/조직/저장소)");
        }
        return full;
    }

    public Path managedDir(String full) {
        String[] p = full.split("/");
        return env.kitDir().resolve("projects").resolve(p[0]).resolve(p[1]);
    }

    /** 이미 받아 둔 같은 저장소 폴더. 연결한 폴더 → 키트 관리 폴더 → 흔한 위치 순서로 찾는다. 없으면 null */
    public Path findLocal(String full, List<String> known) {
        List<Path> cand = new ArrayList<Path>();
        for (String k : known) {
            if (k != null && !k.trim().isEmpty()) {
                cand.add(java.nio.file.Paths.get(k.trim()));
            }
        }
        cand.add(managedDir(full));
        for (String r : ROOTS) {
            Path root = env.home().resolve(r);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
                for (Path d : ds) {
                    cand.add(d);
                }
            } catch (IOException ignored) {
                // 읽을 수 없는 폴더는 건너뛴다
            }
        }
        for (Path d : cand) {
            String origin = originOf(d);
            if (origin != null && full.equalsIgnoreCase(TeamSetup.fullName(origin))) {
                return d.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    public Path cloneManaged(String full) throws IOException {
        return cloneFrom("https://github.com/" + full + ".git", managedDir(full));
    }

    /** source를 dest에 받는다. dest가 비어 있지 않으면 덮어쓰지 않는다 */
    Path cloneFrom(String source, Path dest) throws IOException {
        if (Files.isDirectory(dest)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dest)) {
                if (ds.iterator().hasNext()) {
                    throw new IllegalArgumentException("받을 폴더에 이미 다른 파일이 있어요: " + dest);
                }
            }
        }
        Files.createDirectories(dest.getParent());
        Git.Result r = Git.run(null, "clone", "--quiet", source, dest.toString());
        if (!r.ok()) {
            throw new IllegalArgumentException("저장소를 받지 못했어요. 비공개 저장소면 GitHub 로그인이 필요해요 (gh auth login): "
                    + r.out.split("\\R")[0]);
        }
        return dest.toAbsolutePath().normalize();
    }

    /** 폴더의 origin 주소를 .git/config에서 바로 읽는다 (폴더마다 git을 띄우지 않게). 저장소가 아니면 null */
    static String originOf(Path dir) {
        Path cfg = dir.resolve(".git").resolve("config");
        if (!Files.isRegularFile(cfg)) {
            return null;
        }
        try {
            boolean origin = false;
            for (String line : new String(Files.readAllBytes(cfg), StandardCharsets.UTF_8).split("\\R")) {
                String t = line.trim();
                if (t.startsWith("[")) {
                    origin = t.replace(" ", "").equals("[remote\"origin\"]");
                } else if (origin && t.startsWith("url")) {
                    int eq = t.indexOf('=');
                    if (eq > 0) {
                        return t.substring(eq + 1).trim();
                    }
                }
            }
        } catch (IOException ignored) {
            // 읽지 못하면 저장소가 아닌 것으로 본다
        }
        return null;
    }
}
