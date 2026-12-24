package kit.command;

import kit.KitCommand;
import kit.Main;
import kit.core.KitEnv;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/**
 * 세션 시작 알림을 한 줄로 묶는다. 예전에는 훅 6개(감시·푸시 리뷰 설치·메모·충돌·팀 리포트·PR 리뷰)가 저마다 줄을 내서 답변 앞에 알림이 줄줄이 붙었다.
 * 이제 이 명령 하나가 그 일들을 차례로 하고, 가장 중요한 알림 하나만 보여 준 뒤 나머지는 개수만 알린다. 전부는 kit notices 로 본다.
 */
@Command(name = "hello", description = "세션 시작 알림: 가장 중요한 하나만 보여 주고 나머지는 kit notices 로 (Claude Code 훅이 부름)")
public class HelloCommand extends Common implements Callable<Integer> {

    /** 우선순위 (앞일수록 먼저 보여 줌). 줄에 이 말이 들어 있으면 그 순위 */
    static final String[] PRIORITY = {"작업 충돌 주의", "내 PR 자동 리뷰", "자동 분석", "푸시 자동 리뷰", "지난 메모", "마무리 메모 없이",
            "자동 감시를 켰어요", "자동 코드 리뷰가 켜", "지난주("};
    static final String PREFIX = "[팀 AI 키트]";
    private static final Pattern WATCH = Pattern.compile("PROM_URL=|INCIDENT_DB_");
    private static final Pattern REVIEW = Pattern.compile("KIT_REVIEW *= *push");

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    @Option(names = "--auto", description = "훅용: 알림이 없으면 아무것도 출력하지 않음")
    boolean auto;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        Path dir = Paths.get(project != null ? project : ".").toAbsolutePath().normalize();
        String guide = read(dir.resolve("AGENTS.md")) + "\n" + read(dir.resolve("CLAUDE.md"));
        boolean git = Files.exists(dir.resolve(".git"));
        String p = dir.toString();
        List<String[]> steps = new ArrayList<String[]>();
        if (WATCH.matcher(guide).find()) {
            steps.add(new String[]{"watch", "--auto", "--project", p});
        }
        if (REVIEW.matcher(guide).find()) {
            steps.add(new String[]{"review", "--auto", "--project", p});
        }
        if (git) {
            steps.add(new String[]{"note", "--morning", "--project", p});
            steps.add(new String[]{"conflicts", "--auto", "--project", p});
            Path share = env.kitDir().resolve("share.json");
            if (Files.exists(share) && Files.size(share) > 0) {
                steps.add(new String[]{"report", "--auto", "--project", p});
            }
            if (Files.exists(dir.resolve(".github/workflows/kit-pr-review.yml"))) {
                steps.add(new String[]{"pr-notes", "--auto", "--project", p});
            }
        }
        List<String> notices = new ArrayList<String>();
        for (String[] s : steps) {
            notices.addAll(notices(run(s)));
        }
        save(env, dir, notices);
        if (notices.isEmpty()) {
            if (!auto) {
                stdout.println("새 알림이 없어요");
            }
            return 0;
        }
        stdout.println(summary(notices));
        return 0;
    }

    /** 가장 중요한 알림 한 줄 + 나머지 개수 */
    public static String summary(List<String> notices) {
        List<String> sorted = new ArrayList<String>(notices);
        sorted.sort((a, b) -> rank(a) - rank(b));   // 같은 순위는 원래 순서 (안정 정렬)
        String top = sorted.get(0);
        int rest = sorted.size() - 1;
        return rest == 0 ? top : top + "\n" + PREFIX + " 그 밖에 알림 " + rest + "개: \"키트 알림 보여줘\" (kit notices)";
    }

    static int rank(String notice) {
        for (int i = 0; i < PRIORITY.length; i++) {
            if (notice.contains(PRIORITY[i])) {
                return i;
            }
        }
        return PRIORITY.length;
    }

    /** 출력에서 알림 줄을 나눈다. "[팀 AI 키트]"로 시작하지 않는 줄은 바로 앞 알림에 붙인다 */
    public static List<String> notices(String out) {
        List<String> list = new ArrayList<String>();
        for (String line : out.split("\\R")) {
            if (line.trim().isEmpty()) {
                continue;
            }
            if (line.startsWith(PREFIX) || list.isEmpty()) {
                list.add(line);
            } else {
                list.set(list.size() - 1, list.get(list.size() - 1) + "\n" + line);
            }
        }
        return list;
    }

    /** 다른 kit 명령을 같은 프로세스에서 돌리고 출력을 받는다 (java 를 여러 번 띄우지 않게). 실패해도 다음 단계로 */
    private String run(String[] args) {
        KitCommand r = root();
        List<String> all = new ArrayList<String>();
        if (r.home != null) {
            all.addAll(Arrays.asList("--home", r.home));
        }
        if (r.repo != null) {
            all.addAll(Arrays.asList("--repo", r.repo));
        }
        all.addAll(Arrays.asList(args));
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        PrintStream old = System.out;
        try {
            System.setOut(new PrintStream(buf, true, "UTF-8"));
            Main.run(all.toArray(new String[0]));
        } catch (UnsupportedEncodingException | RuntimeException e) {
            // 한 단계가 실패해도 세션 시작을 막지 않는다
        } finally {
            System.out.flush();
            System.setOut(old);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String read(Path f) {
        try {
            return Files.exists(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    static Path file(KitEnv env) {
        return env.kitDir().resolve("notices.txt");
    }

    /** 이번 세션 시작의 알림 전부를 남긴다 (kit notices 가 보여 줌). 알림이 없으면 지난 것을 지우지 않는다 */
    private static void save(KitEnv env, Path dir, List<String> notices) throws IOException {
        if (notices.isEmpty()) {
            return;
        }
        StringBuilder b = new StringBuilder("# " + new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date()) + " " + dir.getFileName() + "\n");
        for (String n : notices) {
            b.append(n).append("\n");
        }
        Files.createDirectories(env.kitDir());
        Files.write(file(env), b.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** kit notices: 마지막 세션 시작 때 모은 알림 전부 */
    @Command(name = "notices", description = "마지막으로 세션을 열 때 모은 키트 알림 전부를 보여 준다")
    public static class Notices extends Common implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            Path f = file(env());
            if (!Files.exists(f)) {
                stdout.println("모아 둔 알림이 없어요");
                return 0;
            }
            stdout.print(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
            return 0;
        }
    }
}
