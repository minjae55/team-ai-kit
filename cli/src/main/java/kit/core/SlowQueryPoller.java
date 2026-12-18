package kit.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Grafana 없이 직접 감지: 장애 분석 스킬의 감시 스크립트(watch.py)를 자식 프로세스로 띄워
 * DB 쿼리 통계와 Prometheus를 간격마다 보게 하고, "⚠" 알림 덩어리가 나오면 알림(Alert)으로 바꿔 넘긴다.
 * 감지 자체는 watch.py가 한다 (읽기 전용, DB는 db_query.sh로만). 여기서는 실행·출력 해석·연속 실패 시 종료만 맡는다.
 */
public final class SlowQueryPoller {

    /** watch.py 알림 첫 줄: "[12:34:56] ⚠ 느린 쿼리 2종 (평균 200ms 이상), 커넥션 대기 3건" */
    static final Pattern HEAD = Pattern.compile("^\\[\\d{2}:\\d{2}:\\d{2}] ⚠ (.*)$");
    /** DB가 내려가면 간격마다 이 줄이 나온다. 이만큼 연속이면 감시를 끝낸다 (다음 세션 시작 때 다시 켜진다) */
    static final int MAX_DB_FAILURES = 20;

    public static final class Options {
        public Path project;
        public Path script;
        public Path outDir;
        public int intervalSeconds = 15;
        public int slowMs = 200;
        public int hours = 12;
        public String python = "python3";
    }

    private final Options o;
    private final Map<String, String> env;
    private final Consumer<String> log;

    public SlowQueryPoller(Options o, Map<String, String> env, Consumer<String> log) {
        this.o = o;
        this.env = env;
        this.log = log;
    }

    /** 감시 스크립트 위치: 설치된 스킬(~/.claude/skills) → 키트 저장소 원본 순서. 없으면 null */
    public static Path findScript(KitEnv env) {
        for (Path p : Arrays.asList(
                env.home().resolve(".claude/skills/incident-analysis/scripts/watch.py"),
                env.kitDir().resolve("repo/kit/skills/incident-analysis/scripts/watch.py"))) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    List<String> command() {
        return new ArrayList<String>(Arrays.asList(o.python, o.script.toString(), "--out", o.outDir.toString(),
                "--interval", String.valueOf(o.intervalSeconds), "--slow-ms", String.valueOf(o.slowMs),
                "--minutes", String.valueOf(o.hours * 60)));
    }

    /** 감시를 돌리고 끝날 때까지 기다린다. 알림 덩어리마다 onAlert를 부른다. 종료 코드를 돌려준다 */
    public int run(Consumer<AlertWatch.Alert> onAlert) throws IOException, InterruptedException {
        Files.createDirectories(o.outDir);
        ProcessBuilder pb = new ProcessBuilder(command()).directory(o.project.toFile()).redirectErrorStream(true);
        pb.environment().putAll(env);
        Process pr = pb.start();
        pr.getOutputStream().close();
        Runtime.getRuntime().addShutdownHook(new Thread(pr::destroy));   // kit watch --stop 으로 꺼지면 감시 스크립트도 같이 끈다
        int failures = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder block = null;
            String head = null;
            String line;
            while ((line = readLine(r)) != null) {
                if (block != null && (line.startsWith(" ") || line.isEmpty())) {
                    block.append(line).append('\n');
                } else {
                    if (block != null) {
                        onAlert.accept(toAlert(head, block.toString()));
                        block = null;
                    }
                    java.util.regex.Matcher m = HEAD.matcher(line);
                    if (m.matches()) {
                        head = m.group(1);
                        block = new StringBuilder(line).append('\n');
                        failures = 0;
                    } else {
                        log.accept(line);
                        if (line.contains("DB 조회 실패")) {
                            if (++failures >= MAX_DB_FAILURES) {
                                log.accept("DB 조회가 " + failures + "번 연속 실패해 감시를 끝냄 (DB가 다시 켜지면 다음 세션 시작 때 다시 켜짐)");
                                pr.destroy();
                                break;
                            }
                        } else if (line.contains("]")) {
                            failures = 0;
                        }
                    }
                }
                // watch.py는 알림 덩어리를 한 번에 출력한다. 더 읽을 것이 없으면 덩어리가 끝난 것으로 본다
                if (block != null && !ready(r)) {
                    Thread.sleep(200);
                    if (!ready(r)) {
                        onAlert.accept(toAlert(head, block.toString()));
                        block = null;
                    }
                }
            }
            if (block != null) {
                onAlert.accept(toAlert(head, block.toString()));
            }
        }
        return pr.waitFor();
    }

    private static boolean ready(BufferedReader r) {
        try {
            return r.ready();
        } catch (IOException e) {
            return false;
        }
    }

    /** 감시 스크립트를 끄면 스트림이 닫혀 예외가 난다. 그때는 끝난 것으로 본다 */
    private static String readLine(BufferedReader r) {
        try {
            return r.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    AlertWatch.Alert toAlert(String head, String block) {
        AlertWatch.Alert a = new AlertWatch.Alert();
        a.name = head.contains("느린 쿼리") ? "느린 쿼리" : "지표 이상";
        // 쿨다운 단위: 프로젝트 + 종류 + 가장 시간을 많이 쓴 쿼리 첫 줄 (같은 쿼리가 계속 느리면 쿨다운 동안 한 번만 분석)
        String first = "";
        String[] lines = block.split("\n");
        for (int i = 0; i + 1 < lines.length; i++) {
            if (lines[i].trim().matches("^1[.)] .*")) {   // "1. 평균 …" 다음 줄이 쿼리 문장
                String t = lines[i + 1].trim();
                first = t.length() > 120 ? t.substring(0, 120) : t;
                break;
            }
        }
        a.key = "poll:" + o.project.getFileName() + ":" + a.name + ":" + first;
        a.project = o.project.getFileName().toString();
        a.text = "감시 스크립트(watch.py)가 방금 감지한 내용 (DB 쿼리 통계·지표, 실행 계획 포함):\n" + block;
        return a;
    }
}
