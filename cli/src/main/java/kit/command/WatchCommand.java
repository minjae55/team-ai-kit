package kit.command;

import com.sun.net.httpserver.HttpServer;
import kit.core.AlertWatch;
import kit.core.KitEnv;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Command(name = "watch", description = "느린 쿼리·지표 이상을 감지하거나 알림 웹훅을 받아 incident-analysis로 원인을 자동 분석한다 (읽기 전용, 같은 알림은 쿨다운 동안 한 번)")
public class WatchCommand extends Common implements Callable<Integer> {

    @Option(names = "--project", description = "분석할 프로젝트 폴더 (AGENTS.md가 있는 곳). 여러 번 주면 여러 프로젝트의 알림을 함께 받는다. --auto 는 생략하면 지금 폴더")
    List<String> projectList;

    @Option(names = "--poll", description = "Grafana 없이 직접 감지: DB 쿼리 통계와 Prometheus를 간격마다 보고(watch.py), 느린 쿼리가 생기면 분석한다")
    boolean poll;

    @Option(names = "--auto", description = "세션 시작 훅용: 지금 폴더의 AGENTS.md에 PROM_URL·INCIDENT_DB_* 가 있으면 직접 감지를 뒤에서 켠다 (이미 켜져 있으면 그대로). 끄려면 kit watch --stop, 다시는 안 켜려면 ~/.kit/watch-off 파일")
    boolean auto;

    @Option(names = "--stop", description = "뒤에서 켜진 직접 감지를 모두 끈다")
    boolean stop;

    @Option(names = "--no-webhook", description = "웹훅을 받지 않는다 (직접 감지만)")
    boolean noWebhook;

    @Option(names = "--interval", description = "직접 감지 간격(초, 기본 15)")
    int interval = 15;

    @Option(names = "--slow-ms", description = "이 평균 시간 이상인 쿼리를 느린 쿼리로 봄 (기본 200)")
    int slowMs = 200;

    @Option(names = "--hours", description = "직접 감지를 켜 둘 시간 (기본 12, 세션을 열 때마다 다시 켜진다)")
    int hours = 12;

    @Option(names = "--port", description = "받을 포트 (기본 47400)")
    int port = 47400;

    @Option(names = "--listen-all", description = "모든 주소에서 받기 (Docker 안의 Grafana가 보내야 할 때). 주소의 토큰이 있어야만 받는다")
    boolean listenAll;

    @Option(names = "--cooldown", description = "같은 알림을 다시 분석하기까지 분 (기본 30)")
    int cooldown = 30;

    @Option(names = "--max-per-day", description = "24시간 최대 분석 횟수 (기본 10)")
    int maxPerDay = 10;

    @Option(names = "--slack-webhook-file", description = "Slack 웹훅 주소가 든 파일 경로 (주소는 화면에 출력하지 않음)")
    String slackFile;

    @Option(names = "--dry-run", description = "AI를 부르지 않고 받은 알림과 보낼 요청만 기록 (연결 시험용)")
    boolean dryRun;

    @Option(names = "--claude", description = "claude 실행 파일 (기본: claude)")
    String claude = "claude";

    @Option(names = "--no-notify", description = "데스크톱 알림을 띄우지 않음")
    boolean noNotify;

    private static java.nio.channels.FileLock heldLock;
    /** 분석이 끝난 뒤에도 감지를 건너뛸 시간: 분석의 마지막 쿼리가 다음 감시 간격 통계에 잡힐 수 있어서 */
    static final long QUIET_AFTER_ANALYSIS_MS = 30_000;

    /** 테스트용: 서버가 뜨면 내려가는 래치 */
    static CountDownLatch startedForTest;
    static HttpServer serverForTest;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        if (stop) {
            return stopAll(env);
        }
        if (auto) {
            return startAuto(env);
        }
        if (projectList == null || projectList.isEmpty()) {
            stdout.println("--project 로 프로젝트 폴더를 알려 주세요");
            return 1;
        }
        // 프로젝트 이름(폴더 이름) → 폴더. 알림이 어느 프로젝트 것인지는 주소 끝(/alert/<토큰>/<이름>) 또는 알림 라벨 project로 정한다
        Map<String, Path> projects = new LinkedHashMap<String, Path>();
        for (String p : projectList) {
            Path dir = Paths.get(p).toAbsolutePath().normalize();
            if (!Files.isDirectory(dir)) {
                stdout.println("프로젝트 폴더가 없습니다: " + dir);
                return 1;
            }
            String name = dir.getFileName().toString();
            if (projects.containsKey(name)) {
                stdout.println("폴더 이름이 같은 프로젝트가 둘 있습니다: " + name + " (주소로 구분할 수 없어요)");
                return 1;
            }
            projects.put(name, dir);
        }
        Path proj = projects.values().iterator().next();
        AlertWatch.Options o = new AlertWatch.Options();
        o.project = proj;
        o.cooldownMinutes = cooldown;
        o.maxPerDay = maxPerDay;
        o.dryRun = dryRun;
        o.claude = claude;
        o.desktopNotify = !noNotify;
        // Slack 웹훅 주소 파일: 옵션으로 주거나, ~/.kit/slack-webhook 이 있으면 자동으로 쓴다 (주소는 화면에 출력하지 않음)
        Path defaultSlack = env.kitDir().resolve("slack-webhook");
        o.slackWebhookFile = slackFile != null ? Paths.get(slackFile) : Files.isRegularFile(defaultSlack) ? defaultSlack : null;
        AlertWatch watch = new AlertWatch(env, o);
        String token = token(env);
        ExecutorService worker = Executors.newSingleThreadExecutor();   // 한 번에 하나씩 분석
        if (poll) {
            java.nio.channels.FileLock lock = lock(env, proj);
            if (lock == null) {
                stdout.println("이미 감시 중: " + proj.getFileName());
                return 0;
            }
            heldLock = lock;   // 끝날 때까지 잠금을 쥐고 있는다
            Path pidFile = lockFile(env, proj).resolveSibling(proj.getFileName() + ".pid");
            Files.write(pidFile, pid().getBytes(StandardCharsets.UTF_8));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Files.deleteIfExists(pidFile);
                } catch (java.io.IOException ignored) {
                    // 다음 --stop 이 정리한다
                }
            }));
            Path script = kit.core.SlowQueryPoller.findScript(env);
            if (script == null) {
                stdout.println("감시 스크립트(incident-analysis/scripts/watch.py)를 찾지 못했어요. kit sync 로 스킬을 받으세요");
                return 1;
            }
            for (Path dir : projects.values()) {
                kit.core.SlowQueryPoller.Options po = new kit.core.SlowQueryPoller.Options();
                po.project = dir;
                po.script = script;
                po.outDir = env.kitDir().resolve("watch").resolve(dir.getFileName().toString());
                po.intervalSeconds = projectInt(dir, "WATCH_INTERVAL", interval, 5, 3600);
                po.slowMs = projectInt(dir, "WATCH_SLOW_MS", slowMs, 1, 600000);
                po.hours = hours;
                po.python = python(env);
                kit.core.SlowQueryPoller poller = new kit.core.SlowQueryPoller(po, AlertWatch.projectEnv(dir), line -> {
                    log(dir.getFileName() + " " + line);
                    watch.otherDbNote(dir.getFileName().toString(), line);   // 테스트 DB 등 감시 대상 밖의 일: 분석 없이 다음 대화에 한 줄
                });
                // AI가 분석하며 DB에 낸 확인 쿼리가 다시 느린 쿼리로 감지되지 않게: 분석 중과 끝난 뒤 잠깐은 이 프로젝트 감지를 건너뛴다
                java.util.concurrent.atomic.AtomicLong busyUntil = new java.util.concurrent.atomic.AtomicLong(0);
                Thread t = new Thread(() -> {
                    try {
                        int code = poller.run(a -> {
                            if (System.currentTimeMillis() < busyUntil.get()) {
                                log("건너뜀 " + a.name + ": 분석 중이거나 방금 끝남 (AI가 분석하며 실행한 쿼리일 수 있음)");
                                return;
                            }
                            String skip = watch.admit(a, System.currentTimeMillis());
                            if (skip != null) {
                                log("건너뜀 " + a.name + ": " + skip);
                                return;
                            }
                            log("감지 → 분석 시작 " + a.name + " · " + dir.getFileName() + (dryRun ? " (연습 실행)" : ""));
                            watch.notifyDetected(a, dir);
                            busyUntil.set(Long.MAX_VALUE);
                            worker.submit(() -> {
                                try {
                                    log("분석 끝 " + a.name + " → " + watch.analyze(a, dir));
                                } catch (Exception e) {
                                    log("분석 실패 " + a.name + ": " + e.getMessage());
                                } finally {
                                    busyUntil.set(System.currentTimeMillis() + QUIET_AFTER_ANALYSIS_MS);
                                }
                            });
                        });
                        log(dir.getFileName() + " 감시 끝 (종료 코드 " + code + ")");
                    } catch (Exception e) {
                        log(dir.getFileName() + " 감시 실패: " + e.getMessage());
                    }
                }, "poll-" + dir.getFileName());
                t.start();
                if (noWebhook) {
                    t.join();
                }
            }
            if (noWebhook) {
                worker.shutdown();
                worker.awaitTermination(15, java.util.concurrent.TimeUnit.MINUTES);   // 진행 중인 분석은 마치고 끝낸다
                return 0;
            }
        }

        HttpServer server = HttpServer.create(new InetSocketAddress(listenAll ? "0.0.0.0" : "127.0.0.1", port), 0);
        server.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            int code = 404;
            String reply = "not found";
            if ("/health".equals(path)) {
                code = 200;
                reply = "ok";
            } else if ((path.equals("/alert/" + token) || path.startsWith("/alert/" + token + "/")) && "POST".equals(ex.getRequestMethod())) {
                String suffix = path.length() > ("/alert/" + token).length() ? path.substring(("/alert/" + token + "/").length()) : null;
                String body = read(ex.getRequestBody());
                try {
                    List<AlertWatch.Alert> alerts = AlertWatch.parse(body);
                    for (AlertWatch.Alert a : alerts) {
                        Path target = route(projects, suffix, a.project);
                        if (target == null) {
                            log("건너뜀 " + a.name + ": 어느 프로젝트 알림인지 모름 (주소 끝에 프로젝트 이름을 붙이거나 알림 라벨 project를 넣으세요: "
                                    + String.join(", ", projects.keySet()) + ")");
                            continue;
                        }
                        String skip = watch.admit(a, System.currentTimeMillis());
                        if (skip != null) {
                            log("건너뜀 " + a.name + ": " + skip);
                            continue;
                        }
                        log("분석 시작 " + a.name + " · " + target.getFileName() + (dryRun ? " (연습 실행)" : ""));
                        worker.submit(() -> {
                            try {
                                log("분석 끝 " + a.name + " → " + watch.analyze(a, target));
                            } catch (Exception e) {
                                log("분석 실패 " + a.name + ": " + e.getMessage());
                            }
                        });
                    }
                    if (alerts.isEmpty()) {
                        log("받음: firing 알림 없음 (해결 알림 등)");
                    }
                    code = 200;
                    reply = "ok";
                } catch (Exception e) {
                    code = 400;
                    reply = "bad request";
                }
            } else if (path.startsWith("/alert/")) {
                code = 403;
                reply = "forbidden";
            }
            byte[] b = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        server.start();
        String host = listenAll ? "host.docker.internal" : "127.0.0.1";
        stdout.println("알림 자동 분석 대기 중 (끝내려면 Ctrl+C)");
        if (projects.size() == 1) {
            stdout.println("  프로젝트: " + proj);
            stdout.println("  웹훅 주소: http://" + host + ":" + port + "/alert/" + token);
        } else {
            stdout.println("  프로젝트 " + projects.size() + "개 (Grafana 연락처마다 자기 주소를 넣거나, 알림 라벨 project=<이름>을 붙여 공통 주소로)");
            for (Map.Entry<String, Path> e : projects.entrySet()) {
                stdout.println("    " + e.getKey() + ": http://" + host + ":" + port + "/alert/" + token + "/" + e.getKey() + "  (" + e.getValue() + ")");
            }
            stdout.println("    공통 주소: http://" + host + ":" + port + "/alert/" + token);
        }
        stdout.println("    (Grafana가 Docker 안에 있으면 --listen-all 로 띄우고 host.docker.internal 주소를 쓴다)");
        stdout.println("  같은 알림 쿨다운 " + cooldown + "분, 24시간 최대 " + maxPerDay + "번" + (dryRun ? ", 연습 실행(AI 안 부름)" : ""));
        stdout.println("  결과: " + watch.alertsDir() + "");
        stdout.println("  Slack 요약 보내기: " + (o.slackWebhookFile != null ? "켜짐" : "꺼짐 (켜려면 Slack 웹훅 주소를 ~/.kit/slack-webhook 파일에 넣기)"));
        if (startedForTest != null) {
            serverForTest = server;
            startedForTest.countDown();
            return 0;
        }
        Thread.currentThread().join();
        return 0;
    }

    /** 프로젝트 AGENTS.md에 DB·지표 설정(INCIDENT_DB_*, PROM_URL)이 있으면 true */
    public static boolean watchable(Path project) throws java.io.IOException {
        Map<String, String> e = AlertWatch.projectEnv(project);
        return e.containsKey("PROM_URL") || e.keySet().stream().anyMatch(k -> k.startsWith("INCIDENT_DB_"));
    }

    /** 프로젝트 AGENTS.md 의 팀 목표값(WATCH_SLOW_MS·WATCH_INTERVAL)이 있으면 그 값, 없거나 범위 밖이면 기본값 */
    public static int projectInt(Path dir, String key, int fallback, int min, int max) {
        try {
            String v = AlertWatch.projectEnv(dir).get(key);
            int n = v == null ? fallback : Integer.parseInt(v.trim());
            return n < min || n > max ? fallback : n;
        } catch (IOException | NumberFormatException e) {
            return fallback;
        }
    }

    private int startAuto(KitEnv env) throws Exception {
        Path dir = Paths.get(projectList != null && !projectList.isEmpty() ? projectList.get(0) : ".").toAbsolutePath().normalize();
        if (Files.exists(env.kitDir().resolve("watch-off")) || !watchable(dir)) {
            return 0;   // 끈 사람, DB·지표 설정이 없는 프로젝트는 조용히 넘어간다
        }
        java.nio.channels.FileLock probe = lock(env, dir);
        if (probe == null) {
            return 0;   // 이미 감시 중
        }
        probe.release();
        probe.channel().close();
        String jar = Paths.get(WatchCommand.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        String javaExe = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> args = new java.util.ArrayList<String>(java.util.Arrays.asList(javaExe, "-Xmx64m", "-jar", jar,
                "--home", env.home().toString(), "--repo", env.repoUrl(), "watch", "--poll", "--no-webhook", "--project", dir.toString(),
                "--interval", String.valueOf(projectInt(dir, "WATCH_INTERVAL", interval, 5, 3600)),
                "--slow-ms", String.valueOf(projectInt(dir, "WATCH_SLOW_MS", slowMs, 1, 600000)), "--hours", String.valueOf(hours)));
        if (dryRun) {
            args.add("--dry-run");
        }
        if (noNotify) {
            args.add("--no-notify");
        }
        List<String> cmd = new java.util.ArrayList<String>();
        if (kit.core.WindowsShortcut.isWindows()) {
            cmd.addAll(java.util.Arrays.asList("cmd", "/c", "start", "\"kit watch\"", "/min"));
        } else {
            if (new java.io.File("/usr/bin/setsid").canExecute()) {
                cmd.add("/usr/bin/setsid");   // 세션(AI 도구)이 끝나도 같이 꺼지지 않게
            }
            cmd.add("nohup");
        }
        cmd.addAll(args);
        Path logFile = env.kitDir().resolve("watch").resolve(dir.getFileName() + ".log");
        Files.createDirectories(logFile.getParent());
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        pb.environment().put("PATH", AlertWatch.withToolPaths(pb.environment().get("PATH"), env.home()));
        pb.start().getOutputStream().close();
        stdout.println("[팀 AI 키트] 느린 쿼리 자동 감시를 켰어요: " + dir.getFileName() + " (" + projectInt(dir, "WATCH_INTERVAL", interval, 5, 3600)
                + "초마다, 평균 " + projectInt(dir, "WATCH_SLOW_MS", slowMs, 1, 600000)
                + "ms 이상이면 분석해 알림. 끄기: kit watch --stop)");
        return 0;
    }

    private int stopAll(KitEnv env) throws java.io.IOException {
        int n = killAll(env);
        stdout.println(n == 0 ? "켜진 자동 감시가 없어요" : "자동 감시 " + n + "개를 껐어요. 다시는 자동으로 켜지 않으려면: touch ~/.kit/watch-off");
        return 0;
    }

    /** 켜진 자동 감시를 모두 끄고 끈 개수를 돌려준다 (kit uninstall 도 쓴다) */
    public static int killAll(KitEnv env) throws java.io.IOException {
        Path dir = env.kitDir().resolve("watch");
        int n = 0;
        if (Files.isDirectory(dir)) {
            try (java.util.stream.Stream<Path> files = Files.list(dir)) {
                for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".pid"))::iterator) {
                    String pid = new String(Files.readAllBytes(f), StandardCharsets.UTF_8).trim();
                    if (pid.matches("\\d+")) {
                        String[] kill = kit.core.WindowsShortcut.isWindows() ? new String[]{"taskkill", "/PID", pid, "/T", "/F"} : new String[]{"kill", pid};
                        try {
                            new ProcessBuilder(kill).redirectErrorStream(true).start().waitFor();
                            n++;
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    Files.deleteIfExists(f);
                }
            }
        }
        return n;
    }

    /** 그 프로젝트의 감시가 지금 돌고 있는지 (다른 프로세스가 잠금을 잡고 있으면 돌고 있는 것) */
    public static boolean running(KitEnv env, Path project) {
        if (!Files.isRegularFile(lockFile(env, project))) {
            return false;
        }
        try {
            java.nio.channels.FileLock l = lock(env, project);
            if (l == null) {
                return true;
            }
            l.release();
            l.channel().close();
        } catch (java.io.IOException e) {
            return false;
        }
        return false;
    }

    static Path lockFile(KitEnv env, Path project) {
        return env.kitDir().resolve("watch").resolve(project.getFileName() + ".lock");
    }

    /** 프로젝트마다 감시는 하나: 잠금을 잡으면 돌려주고, 다른 감시가 잡고 있으면 null */
    static java.nio.channels.FileLock lock(KitEnv env, Path project) throws java.io.IOException {
        Path f = lockFile(env, project);
        Files.createDirectories(f.getParent());
        java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(f, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
        java.nio.channels.FileLock l;
        try {
            l = ch.tryLock();
        } catch (java.nio.channels.OverlappingFileLockException e) {
            l = null;
        }
        if (l == null) {
            ch.close();
        }
        return l;
    }

    private static String pid() {
        String n = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
        return n.contains("@") ? n.substring(0, n.indexOf('@')) : n;
    }

    private static String python(KitEnv env) {
        String path = AlertWatch.withToolPaths(System.getenv("PATH"), env.home());
        String p = AlertWatch.resolveExecutable("python3", path);
        return p.equals("python3") && kit.core.WindowsShortcut.isWindows() ? AlertWatch.resolveExecutable("python", path) : p;
    }

    /** 주소 끝 이름 → 알림 라벨 project → 프로젝트가 하나면 그것. 정할 수 없으면 null */
    public static Path route(Map<String, Path> projects, String suffix, String label) {
        if (suffix != null && !suffix.isEmpty()) {
            return projects.get(suffix);
        }
        if (label != null && projects.containsKey(label)) {
            return projects.get(label);
        }
        return projects.size() == 1 ? projects.values().iterator().next() : null;
    }

    private void log(String msg) {
        stdout.println(new SimpleDateFormat("HH:mm:ss").format(new Date()) + " " + msg);
    }

    static String token(KitEnv env) throws java.io.IOException {
        Path f = env.kitDir().resolve("watch-token");
        if (Files.exists(f)) {
            return new String(Files.readAllBytes(f), StandardCharsets.UTF_8).trim();
        }
        byte[] r = new byte[16];
        new SecureRandom().nextBytes(r);
        StringBuilder sb = new StringBuilder();
        for (byte x : r) {
            sb.append(String.format("%02x", x));
        }
        Files.createDirectories(f.getParent());
        Files.write(f, sb.toString().getBytes(StandardCharsets.UTF_8));
        return sb.toString();
    }

    private static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 1_000_000) {
                break;
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
