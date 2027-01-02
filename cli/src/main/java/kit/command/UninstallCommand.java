package kit.command;

import kit.adapter.ToolAdapter;
import kit.core.Installer;
import kit.core.KitEnv;
import kit.core.LockFile;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

@Command(name = "uninstall", description = "키트가 설치한 것만 제거한다 (개인 스킬과 직접 쓴 지침은 그대로)")
public class UninstallCommand extends Common implements Callable<Integer> {

    @Option(names = "--purge", description = "흔적 없이 완전 삭제: 키트 폴더(~/.kit: 실행 파일·저장소·기록)와 PATH 등록(셸 설정 줄, Windows 사용자 PATH)까지 지운다")
    boolean purge;

    @Option(names = "--dry-run", description = "지울 내용만 보여 주고 아무것도 바꾸지 않는다")
    boolean dryRun;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        LockFile lock = LockFile.readOrNull(env.lockFile());
        if (lock == null && !purge && ReviewCommand.kitHooks(env).isEmpty() && countWatches(env) == 0) {
            stdout.println("설치 기록이 없어 지울 것이 없습니다");
            return 0;
        }
        List<kit.ui.WorkspaceWorktrees.Tree> trees = kit.ui.WorkspaceWorktrees.scan(env);
        List<kit.ui.WorkspaceWorktrees.Tree> dirtyTrees = new ArrayList<kit.ui.WorkspaceWorktrees.Tree>();
        if (purge) {
            for (kit.ui.WorkspaceWorktrees.Tree t : trees) {
                if (t.dirty) {
                    dirtyTrees.add(t);
                }
            }
        }
        if (!dryRun && !dirtyTrees.isEmpty()) {
            // 키트 폴더를 지우면 worktree의 커밋 안 한 코드가 사라진다. 도구 연결 해제를 포함해 아무것도 바꾸기 전에 멈춘다
            for (kit.ui.WorkspaceWorktrees.Tree t : dirtyTrees) {
                stdout.println("  ⚠️ 커밋 안 한 변경이 있는 세션 worktree: " + t.worktree + " (" + t.task + ")");
            }
            stdout.println("커밋하지 않은 변경이 있는 세션 worktree " + dirtyTrees.size() + "개가 있어 아무것도 지우지 않았습니다. "
                    + "화면 Workspace에서 합치거나, 그 폴더에서 커밋·되돌린 뒤 다시 하세요");
            return 1;
        }
        stdout.println(dryRun ? "[미리보기] 제거" : "제거");
        if (lock != null) {
            Installer inst = new Installer(env, out(), dryRun);
            for (String id : lock.tools.keySet()) {
                inst.uninstallTool(id, ToolAdapter.byId(id), lock);
            }
        }
        kit.core.ClaudeHooks hooks = new kit.core.ClaudeHooks(env);
        if (hooks.enabled()) {
            stdout.println("  Claude Code 자동 업데이트·사용 기록 훅 해제");
        }
        kit.core.AutoSync auto = new kit.core.AutoSync(env);
        if (auto.enabled()) {
            stdout.println("  자동 업데이트 예약 작업 해제 (" + kit.core.AutoSync.describe() + ")");
        }
        java.util.List<Path> reviewHooks = ReviewCommand.kitHooks(env);
        for (Path h : reviewHooks) {
            stdout.println("  푸시 자동 리뷰 훅 삭제 " + h);
        }
        int watches = countWatches(env);
        if (watches > 0) {
            stdout.println("  켜진 자동 감시 " + watches + "개 끄기");
        }
        if (!purge && !trees.isEmpty()) {
            stdout.println("  워크스페이스 세션 worktree " + trees.size() + "개는 그대로 둬요 (키트 폴더와 함께 지우는 건 --purge)");
        }
        if (purge) {
            for (kit.ui.WorkspaceWorktrees.Tree t : trees) {
                if (t.dirty) {
                    stdout.println("  ⚠️ 커밋 안 한 변경이 있는 세션 worktree: " + t.worktree + " (" + t.task + ")");
                } else {
                    stdout.println("  세션 worktree 정리 " + t.worktree + " (저장소 " + t.repoRoot
                            + (t.branch == null ? "" : ", 브랜치 " + t.branch + "는 남김") + ")");
                }
            }
            if (!dirtyTrees.isEmpty()) {
                stdout.println("  → 이대로는 완전 삭제가 멈춰요. 화면 Workspace에서 합치거나, 그 폴더에서 커밋·되돌린 뒤 다시 하세요");
            }
            for (Path rc : shellPathLines(env)) {
                stdout.println("  PATH 등록 줄 삭제 " + rc + " (# team-ai-kit 표시 줄)");
            }
            if (windowsUserPathHasKit(env)) {
                stdout.println("  Windows 사용자 PATH에서 삭제 " + env.kitDir().resolve("bin"));
            }
            for (Path b : kitBackups(env)) {
                stdout.println("  키트가 처음 바꿀 때 만든 백업 삭제 " + b);
            }
            if (Files.exists(env.kitDir())) {
                stdout.println("  키트 폴더 삭제 " + env.kitDir() + " (kit 실행 파일, 받아 둔 저장소, 사용 기록, 평가, 오류 아카이브, 화면 설정)");
                int unsent = new kit.core.ErrorArchive(env).unsent().size();
                if (unsent > 0) {
                    stdout.println("  ⚠️ 제출 안 한 오류 " + unsent + "개도 함께 지워져요 (남기려면 먼저 kit archive send)");
                }
            }
        }
        if (dryRun) {
            removeShortcuts(true);
            stdout.println("미리보기 끝. 아무것도 바꾸지 않았습니다");
            return 0;
        }
        hooks.disable();
        auto.disable();
        WatchCommand.killAll(env);
        for (Path h : reviewHooks) {
            Files.deleteIfExists(h);
        }
        removeShortcuts(dryRun);
        Files.deleteIfExists(env.lockFile());
        if (purge) {
            for (Path rc : shellPathLines(env)) {
                removePathLine(rc);
            }
            removeFromWindowsUserPath(env);
            for (Path b : kitBackups(env)) {
                Files.deleteIfExists(b);
            }
            if (stopRunningUi(env)) {
                stdout.println("  뒤에서 켜져 있던 kit 화면을 껐습니다");
            }
            for (kit.ui.WorkspaceWorktrees.Tree t : trees) {
                String err = kit.ui.WorkspaceWorktrees.remove(t);
                if (err != null) {
                    stdout.println("  세션 worktree를 git에서 떼지 못해 폴더만 지워요: " + t.worktree + (err.isEmpty() ? "" : " (" + err + ")"));
                }
            }
            List<Path> locked = deleteWhatWeCan(env.kitDir());
            for (kit.ui.WorkspaceWorktrees.Tree t : trees) {
                kit.ui.WorkspaceWorktrees.prune(t);   // 떼지 못하고 폴더만 지운 worktree의 기록까지 치운다
            }
            if (!locked.isEmpty()) {
                if (!kit.core.WindowsShortcut.isWindows()) {
                    throw new java.io.IOException("지우지 못한 파일: " + locked);
                }
                // Windows: 지금 돌고 있는 kit(이 명령이나 화면 서버)이 kit.jar 를 잡고 있다 → 끝난 뒤 지우는 작업을 띄운다
                deferredDelete(env);
                stdout.println("  실행 중인 kit 파일(" + locked.get(0).getFileName() + ")은 kit이 꺼진 뒤 몇 초 안에 지워져요");
            }
        }
        stdout.println("완료");
        return 0;
    }

    static int countWatches(KitEnv env) throws java.io.IOException {
        Path dir = env.kitDir().resolve("watch");
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (java.util.stream.Stream<Path> s = Files.list(dir)) {
            return (int) s.filter(x -> x.toString().endsWith(".pid")).count();
        }
    }

    /** 지울 수 있는 것은 다 지우고, 잠겨서 못 지운 파일 목록을 돌려준다 (Windows에서 실행 중인 kit.jar) */
    static List<Path> deleteWhatWeCan(Path root) throws java.io.IOException {
        List<Path> locked = new ArrayList<Path>();
        if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return locked;
        }
        List<Path> paths = new ArrayList<Path>();
        try (java.util.stream.Stream<Path> s = Files.walk(root)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(paths::add);
        }
        for (Path p : paths) {
            try {
                deleteOne(p);
            } catch (java.nio.file.DirectoryNotEmptyException e) {
                // 안에 잠긴 파일이 남은 폴더
            } catch (java.io.IOException e) {
                locked.add(p);
            }
        }
        return locked;
    }

    /** kit ui 가 남긴 ~/.kit/ui-server.json 으로 떠 있는 화면 서버를 끈다 (이 명령을 실행 중인 화면 자신은 빼고) */
    static boolean stopRunningUi(KitEnv env) {
        Path f = env.kitDir().resolve("ui-server.json");
        try {
            if (!Files.isRegularFile(f)) {
                return false;
            }
            com.fasterxml.jackson.databind.JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().readTree(f.toFile());
            int port = n.path("port").asInt(0);
            String token = n.path("token").asText("");
            if (port <= 0 || String.valueOf(port).equals(System.getProperty("kit.ui.port"))) {
                return false;
            }
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + port + "/api/shutdown").openConnection();
            c.setRequestMethod("POST");
            c.setRequestProperty("X-Kit-Token", token);
            c.setConnectTimeout(1000);
            c.setReadTimeout(2000);
            c.setDoOutput(true);
            c.getOutputStream().close();
            boolean ok = c.getResponseCode() == 200;
            if (ok) {
                Thread.sleep(1500);   // 프로세스가 끝나 kit.jar 가 풀릴 때까지
            }
            return ok;
        } catch (Exception e) {
            return false;   // 이미 꺼져 있음
        }
    }

    /** Windows는 읽기 전용 파일(git이 받아 둔 .git/objects)을 그냥은 못 지운다 → 읽기 전용을 풀고 다시 */
    private static void deleteOne(Path p) throws java.io.IOException {
        try {
            Files.delete(p);
        } catch (java.nio.file.AccessDeniedException e) {
            if (!kit.core.WindowsShortcut.isWindows()) {
                throw e;
            }
            Files.setAttribute(p, "dos:readonly", false, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            Files.delete(p);
        }
    }

    /** 이 kit 이 끝난 뒤 ~/.kit 을 마저 지우는 cmd 작업 (3초 간격으로 10번까지 다시 시도) */
    private static void deferredDelete(KitEnv env) {
        String dir = env.kitDir().toString();
        String cmd = "for /l %i in (1,1,10) do @if exist \"" + dir + "\" (ping -n 4 127.0.0.1 >nul & attrib -r /s /d \"" + dir + "\\*\" >nul 2>nul & rmdir /s /q \"" + dir + "\" 2>nul)";
        try {
            new ProcessBuilder("cmd", "/c", cmd).directory(env.home().toFile())
                    .redirectErrorStream(true).redirectOutput(new java.io.File("NUL")).start();
        } catch (java.io.IOException ignored) {
            // 못 띄우면 다음에 kit uninstall --purge 를 다시 하면 된다
        }
    }

    /** get.ps1 안내대로 사용자 PATH(레지스트리)에 넣은 %USERPROFILE%\.kit\bin 이 있는지 */
    static boolean windowsUserPathHasKit(KitEnv env) {
        if (!kit.core.WindowsShortcut.isWindows()) {
            return false;
        }
        String out = userPathScript(env, false);
        return out != null && out.contains("KIT_IN_PATH");
    }

    private static void removeFromWindowsUserPath(KitEnv env) {
        if (kit.core.WindowsShortcut.isWindows()) {
            userPathScript(env, true);
        }
    }

    /** 테스트가 실제 사용자 PATH(레지스트리)를 읽거나 바꾸지 않게 끄는 스위치 */
    static boolean userPathOff;

    private static String userPathScript(KitEnv env, boolean remove) {
        if (userPathOff) {
            return null;
        }
        String bin = env.kitDir().resolve("bin").toString().replace("'", "''");
        String ps = "$p=[Environment]::GetEnvironmentVariable('Path','User'); if($p){"
                + "$k=@($p -split ';' | Where-Object { $_ -and ($_.TrimEnd('\\') -ieq '" + bin + "') });"
                + "if($k.Count -gt 0){ 'KIT_IN_PATH';"
                + (remove ? "$n=($p -split ';' | Where-Object { $_ -and ($_.TrimEnd('\\') -ine '" + bin + "') }) -join ';';"
                        + "[Environment]::SetEnvironmentVariable('Path',$n,'User') }}" : "}}");
        try {
            Process pr = new ProcessBuilder(kit.core.WindowsShortcut.powershell(), "-NoProfile", "-NonInteractive", "-Command", ps)
                    .redirectErrorStream(true).start();
            pr.getOutputStream().close();
            String out = new String(readAllBytes(pr.getInputStream()), StandardCharsets.UTF_8);
            pr.waitFor();
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readAllBytes(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) != -1) {
            buf.write(b, 0, n);
        }
        return buf.toByteArray();
    }

    static final String PATH_MARK = "# team-ai-kit";

    /** install.sh가 PATH 줄(… .kit/bin … # team-ai-kit)을 넣은 셸 설정 파일 */
    static List<Path> shellPathLines(KitEnv env) throws java.io.IOException {
        List<Path> out = new ArrayList<Path>();
        for (String name : new String[]{".zshrc", ".bashrc", ".bash_profile", ".profile"}) {
            Path rc = env.home().resolve(name);
            if (Files.isRegularFile(rc)) {
                for (String line : Files.readAllLines(rc, StandardCharsets.UTF_8)) {
                    if (isKitPathLine(line)) {
                        out.add(rc);
                        break;
                    }
                }
            }
        }
        return out;
    }

    static boolean isKitPathLine(String line) {
        return line.contains(".kit/bin") && line.trim().endsWith(PATH_MARK);
    }

    /** 키트가 넣은 줄만 지운다. 그 줄 바로 앞에 install.sh가 넣은 빈 줄도 함께 */
    /** 키트가 지침·설정 파일을 처음 바꾸기 전에 남긴 백업. 키트 줄은 이미 빠졌으니 완전 삭제 때 함께 지운다 */
    static List<Path> kitBackups(KitEnv env) {
        java.util.Set<Path> files = new java.util.LinkedHashSet<Path>();
        for (ToolAdapter a : ToolAdapter.all()) {
            Path f = a.contextFile(env);
            files.add(f.resolveSibling(f.getFileName() + ".kit-backup"));
        }
        files.add(env.home().resolve(".claude").resolve("settings.json.kit-backup"));
        List<Path> found = new java.util.ArrayList<Path>();
        for (Path b : files) {
            if (Files.isRegularFile(b, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                found.add(b);
            }
        }
        return found;
    }

    static void removePathLine(Path rc) throws java.io.IOException {
        List<String> lines = Files.readAllLines(rc, StandardCharsets.UTF_8);
        List<String> kept = new ArrayList<String>();
        for (String line : lines) {
            if (isKitPathLine(line)) {
                if (!kept.isEmpty() && kept.get(kept.size() - 1).trim().isEmpty()) {
                    kept.remove(kept.size() - 1);
                }
                continue;
            }
            kept.add(line);
        }
        String text = String.join("\n", kept);
        Files.write(rc, (text.isEmpty() ? "" : text + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private void removeShortcuts(boolean dry) throws java.io.IOException {
        java.nio.file.Path removed = kit.core.WindowsShortcut.remove(env(), dry);
        if (removed != null) {
            stdout.println("  시작 메뉴 바로가기 삭제 " + removed);
        }
        java.nio.file.Path app = kit.core.MacApp.remove(env(), dry);
        if (app != null) {
            stdout.println("  '팀 AI 키트' 앱 삭제 " + app);
        }
    }
}
