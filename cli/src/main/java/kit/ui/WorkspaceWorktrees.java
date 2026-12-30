package kit.ui;

import kit.core.Git;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 키트 완전 삭제(uninstall --purge)용: 워크스페이스 세션이 만든 git worktree를 찾아 정리한다.
 * worktree 폴더는 ~/.kit 안에 있어서 폴더만 지우면 원래 저장소에 죽은 worktree 기록이 남고, 커밋 안 한 변경이 사라진다.
 * 세션 브랜치(kit/…)는 커밋이 담겨 있으니 지우지 않는다.
 */
public final class WorkspaceWorktrees {

    private WorkspaceWorktrees() {}

    public static final class Tree {
        public final String task;
        public final Path worktree;
        public final Path repoRoot;
        public final String branch;
        public final boolean exists;
        public final boolean dirty;

        Tree(String task, Path worktree, Path repoRoot, String branch, boolean exists, boolean dirty) {
            this.task = task;
            this.worktree = worktree;
            this.repoRoot = repoRoot;
            this.branch = branch;
            this.exists = exists;
            this.dirty = dirty;
        }
    }

    public static List<Tree> scan(KitEnv env) {
        List<Tree> out = new ArrayList<Tree>();
        WorkspaceStore store = new WorkspaceStore(env.kitDir().resolve("workspace"));
        for (String id : store.ids()) {
            WorkspaceRunner.State st = store.loadState(id);
            if (st.worktree == null || st.repoRoot == null) {
                continue;
            }
            String task = id;
            try {
                task = store.loadConfig(id).task;
            } catch (IOException ignored) {
                // 설정이 깨져도 worktree는 정리한다
            }
            Path wt = Paths.get(st.worktree);
            boolean exists = Files.isDirectory(wt);
            boolean dirty = false;
            if (exists) {
                try {
                    Git.Result r = Git.run(wt, "status", "--porcelain");
                    dirty = !r.ok() || !r.out.trim().isEmpty();   // 상태를 못 읽으면 변경이 있다고 보고 멈춘다
                } catch (IOException e) {
                    dirty = true;
                }
            }
            out.add(new Tree(task, wt, Paths.get(st.repoRoot), st.wtBranch, exists, dirty));
        }
        return out;
    }

    /** 원래 저장소에서 worktree를 뗀다 (변경이 있으면 git이 거절). 실패하면 이유를 돌려준다 */
    public static String remove(Tree t) {
        try {
            if (!Files.isDirectory(t.repoRoot)) {
                return null;   // 원래 저장소가 없으면 기록을 지울 곳도 없다
            }
            Git.Result r = t.exists ? Git.run(t.repoRoot, "worktree", "remove", t.worktree.toString())
                    : Git.run(t.repoRoot, "worktree", "prune");
            return r.ok() ? null : r.out.trim();
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    /** 폴더를 지운 뒤 원래 저장소에 남은 죽은 worktree 기록을 치운다 */
    public static void prune(Tree t) {
        try {
            if (Files.isDirectory(t.repoRoot)) {
                Git.run(t.repoRoot, "worktree", "prune");
            }
        } catch (IOException ignored) {
            // git이 없으면 할 수 있는 것이 없다
        }
    }
}
