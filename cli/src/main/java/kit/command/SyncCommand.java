package kit.command;

import kit.core.SyncService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;

@Command(name = "sync", description = "설치된 도구를 키트 최신 버전(고정했으면 그 버전)으로 맞추고, 무엇이 바뀌었는지 보여 준다")
public class SyncCommand extends Common implements Callable<Integer> {

    @Option(names = "--dry-run", description = "바꿀 내용만 보여 주고 아무것도 바꾸지 않는다")
    boolean dryRun;

    @Option(names = "--quiet", description = "바뀐 게 있을 때만 한 줄 출력 (자동 업데이트 훅용)")
    boolean quiet;

    @Option(names = "--background", hidden = true, description = "운영체제 예약 작업용: 아무것도 출력하지 않고, 바뀐 내용은 다음 Claude 세션 알림으로 남긴다")
    boolean background;

    @Option(names = "--if-older-than", description = "마지막 확인 후 이 시간이 지났을 때만 확인 (예: 6h, 30m)")
    String ifOlderThan;

    @Override
    public Integer call() throws Exception {
        // eval·트리거 시험이 띄운 AI 세션: 내 키트를 바꾸거나 요약을 섞지 않는다
        if (background) {
            quiet = true;
        }
        if (quiet && System.getenv("KIT_EVAL_FIXTURES") != null) {
            return 0;
        }
        // 여러 AI 세션이 동시에 열리면 sync 가 겹쳐 돌아 설치 기록을 서로 덮어쓴다 → 하나만 돌게 잠근다
        FileChannel ch = null;
        FileLock lock = null;
        try {
            Path f = env().kitDir().resolve("sync.lock");
            Files.createDirectories(f.getParent());
            ch = FileChannel.open(f, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = quiet ? ch.tryLock() : ch.lock();
            if (lock == null) {
                ch.close();
                return 0;   // 자동 업데이트: 다른 세션이 이미 하는 중
            }
        } catch (IOException | RuntimeException e) {
            // 잠금을 못 쓰는 환경이면 잠금 없이 진행
        }
        try {
            return sync();
        } finally {
            try {
                if (lock != null) {
                    lock.release();
                }
                if (ch != null) {
                    ch.close();
                }
            } catch (IOException ignored) {
                // 잠금 해제 실패는 무시 (프로세스가 끝나면 풀린다)
            }
        }
    }

    private Integer sync() throws Exception {
        SyncService.Options o = new SyncService.Options();
        o.dryRun = dryRun;
        o.quiet = quiet;
        o.background = background;
        o.ifOlderThan = ifOlderThan;
        try {
            return new SyncService(env(), out(), stdout).run(o);
        } catch (Exception e) {
            if (quiet) {
                return 0; // 자동 업데이트는 실패해도 세션을 방해하지 않는다
            }
            throw e;
        } finally {
            if (!dryRun) {
                // 옛 버전에서 kit auto on 을 켠 사람: 이 버전이 넣는 키트 훅을 마저 넣는다 (키트 훅만 바뀜)
                try {
                    kit.core.ClaudeHooks hooks = new kit.core.ClaudeHooks(env());
                    if (hooks.enabled() && !hooks.upToDate()) {
                        hooks.enable();
                    }
                } catch (Exception ignored) {
                    // 훅 갱신 실패는 sync 를 막지 않는다
                }
            }
            if (quiet && !background && !dryRun) {
                // 예약 작업이 먼저 받아 둔 업데이트 알림을 이 세션에 전한다
                kit.core.SyncService.flushNotice(env(), stdout);
            }
            if (!dryRun) {
                // 옛 버전에서 자동 업데이트를 켠 사람: 운영체제 예약 작업도 마저 등록한다 (Codex·Gemini만 써도 업데이트되게)
                try {
                    kit.core.AutoSync auto = new kit.core.AutoSync(env());
                    if (!auto.enabled() && new kit.core.ClaudeHooks(env()).enabled()) {
                        auto.enable();
                    }
                } catch (Exception ignored) {
                    // 등록 실패는 sync 를 막지 않는다
                }
            }
            if (quiet && !background && !dryRun) {
                // 세션 시작 훅: 몇 시간에 한 번 지난 7일 요약 (훅 설정을 바꾸지 않아도 이미 켠 사람에게 바로 적용됨)
                try {
                    RecapCommand.printIfDue(env(), stdout);
                } catch (RuntimeException ignored) {
                    // 요약 실패는 세션을 방해하지 않는다
                }
            }
        }
    }
}
