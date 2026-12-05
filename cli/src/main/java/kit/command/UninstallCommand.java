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

    @Option(names = "--purge", description = "흔적 없이 완전 삭제: 키트 폴더(~/.kit: 실행 파일·저장소·기록)와 셸 설정의 PATH 줄까지 지운다")
    boolean purge;

    @Option(names = "--dry-run", description = "지울 내용만 보여 주고 아무것도 바꾸지 않는다")
    boolean dryRun;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        LockFile lock = LockFile.readOrNull(env.lockFile());
        if (lock == null && !purge) {
            stdout.println("설치 기록이 없어 지울 것이 없습니다");
            return 0;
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
        if (purge) {
            for (Path rc : shellPathLines(env)) {
                stdout.println("  PATH 등록 줄 삭제 " + rc + " (# team-ai-kit 표시 줄)");
            }
            if (Files.exists(env.kitDir())) {
                stdout.println("  키트 폴더 삭제 " + env.kitDir() + " (kit 실행 파일, 받아 둔 저장소, 사용 기록, 평가, 오류 아카이브, 화면 설정)");
            }
        }
        if (dryRun) {
            stdout.println("미리보기 끝. 아무것도 바꾸지 않았습니다");
            return 0;
        }
        hooks.disable();
        removeWindowsShortcut(dryRun);
        Files.deleteIfExists(env.lockFile());
        if (purge) {
            for (Path rc : shellPathLines(env)) {
                removePathLine(rc);
            }
            Installer.deleteTree(env.kitDir());
        }
        stdout.println("완료");
        return 0;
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

    private void removeWindowsShortcut(boolean dry) throws java.io.IOException {
        java.nio.file.Path removed = kit.core.WindowsShortcut.remove(dry);
        if (removed != null) {
            stdout.println("  시작 메뉴 바로가기 삭제 " + removed);
        }
    }
}
