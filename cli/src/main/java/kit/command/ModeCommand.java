package kit.command;

import kit.adapter.ToolAdapter;
import kit.core.KitEnv;
import kit.core.LockFile;
import kit.core.ManagedBlock;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.Callable;

@Command(name = "mode", description = "지침 모드: light(기본, 머리말·3줄 요약·기록 제안 없이 평소처럼) 또는 full(키트 부가 기능 모두). 인자 없이 지금 모드를 보여 준다")
public class ModeCommand extends Common implements Callable<Integer> {

    @Parameters(index = "0", arity = "0..1", paramLabel = "<light|full>", description = "바꿀 모드")
    String mode;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        if (mode == null) {
            stdout.println("지침 모드: " + describe(env.contextMode()));
            stdout.println("바꾸기: kit mode light | kit mode full");
            return 0;
        }
        String next = mode.trim().toLowerCase();
        if (!next.equals("light") && !next.equals("full")) {
            stdout.println("[오류] light 또는 full 만 쓸 수 있어요");
            return 2;
        }
        Files.createDirectories(env.kitDir());
        Files.write(env.contextModeFile(), (next + "\n").getBytes(StandardCharsets.UTF_8));
        LockFile lock = LockFile.readOrNull(env.lockFile());
        if (lock != null) {
            for (Map.Entry<String, LockFile.ToolState> e : lock.tools.entrySet()) {
                ToolAdapter tool = ToolAdapter.byId(e.getKey());
                if (tool == null || e.getValue().contextFile == null) {
                    continue;
                }
                Path cf = Paths.get(e.getValue().contextFile);
                if (Files.exists(cf) && ManagedBlock.has(cf)) {
                    ManagedBlock.upsert(cf, tool.contextBody(env));
                    stdout.println("  " + tool.displayName() + ": 지침 다시 연결 " + cf);
                }
            }
        }
        if (env.contextModeSource() == null) {
            stdout.println("  [경고] 지금 키트 버전에는 모드 지침 파일이 없어요. kit sync 뒤에 적용돼요");
        }
        stdout.println("지침 모드를 " + describe(next) + "로 바꿨어요. 새 AI 세션부터 적용돼요");
        return 0;
    }

    static String describe(String mode) {
        return "full".equals(mode)
                ? "full (전체: 🍀 머리말·3줄 요약, 오류 기록·마무리 메모 제안, 사용 요약)"
                : "light (가벼운 모드: 머리말·요약·기록 제안 없이 평소처럼, 기본)";
    }
}
