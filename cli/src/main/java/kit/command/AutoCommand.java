package kit.command;

import kit.core.ClaudeHooks;
import kit.core.KitEnv;
import picocli.CommandLine.Command;

import java.util.concurrent.Callable;

@Command(name = "auto", description = "자동 업데이트(운영체제 예약 작업, 모든 AI 도구)와 스킬 사용 기록(Claude Code 훅)을 켜거나 끈다",
        subcommands = {AutoCommand.On.class, AutoCommand.Off.class, AutoCommand.Status.class})
public class AutoCommand implements Runnable {

    @picocli.CommandLine.ParentCommand
    kit.KitCommand parent;

    @Override
    public void run() {
        new picocli.CommandLine(this).usage(System.out);
    }

    @Command(name = "on", description = "켠다: 6시간마다 자동 업데이트(예약 작업), 스킬을 쓰면 사용 기록")
    static class On extends Common implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            KitEnv env = env();
            new ClaudeHooks(env).enable();
            stdout.println("자동 업데이트와 사용 기록을 켰습니다");
            try {
                new kit.core.AutoSync(env).enable();
                stdout.println("  - 6시간마다 kit sync (" + kit.core.AutoSync.describe() + " 예약 작업: Codex·Gemini만 써도 업데이트됨)");
            } catch (java.io.IOException e) {
                stdout.println("  [경고] 예약 작업을 등록하지 못했습니다: " + e.getMessage());
                stdout.println("    Claude Code를 열 때만 자동 업데이트됩니다. 다른 도구는 kit sync 로 받으세요");
            }
            stdout.println("  - Claude 세션을 열 때도 6시간에 한 번 kit sync, 바뀐 게 있으면 세션에 한 줄 알림 (~/.claude/settings.json 에 키트 훅, 처음 바꿀 때 settings.json.kit-backup 으로 백업)");
            stdout.println("  - 스킬을 쓰면 ~/.kit/usage.jsonl 에 기록 (요청 내용은 남기지 않음)");
            stdout.println("  - " + RecapCommand.EVERY_HOURS + "시간에 한 번 지난 7일 스킬 사용 요약을 대화에 한 줄 띄움");
            stdout.println("끄려면: kit auto off");
            return 0;
        }
    }

    @Command(name = "off", description = "끈다: 키트 훅만 지운다 (다른 설정과 직접 만든 훅은 그대로)")
    static class Off extends Common implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            new ClaudeHooks(env()).disable();
            new kit.core.AutoSync(env()).disable();
            stdout.println("자동 업데이트(예약 작업, Claude 훅)와 사용 기록을 껐습니다");
            return 0;
        }
    }

    @Command(name = "status", description = "켜져 있는지 보여 준다")
    static class Status extends Common implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            boolean hooks = new ClaudeHooks(env()).enabled();
            boolean sched = new kit.core.AutoSync(env()).enabled();
            if (!hooks && !sched) {
                stdout.println("꺼짐");
            } else {
                stdout.println("켜짐 (" + (sched ? "예약 작업 " + kit.core.AutoSync.describe() : "예약 작업 없음: Claude Code를 열 때만 업데이트")
                        + (hooks ? " · Claude 훅" : "") + ")");
            }
            return 0;
        }
    }
}
