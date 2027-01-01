package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.KitEnv;
import kit.core.TeamBranch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * 팀 공유 동의. 프로젝트마다 본인이 켠 것만 kit-team 브랜치에 올라간다 (~/.kit/share.json, 이 PC에만).
 * - stats: 주간 숫자 (자동 리뷰가 잡은 문제 수, 충돌 경고 수, 규칙이 된 교정 수, 스킬 사용·교정 수). 요청 원문·코드는 없음
 * - scrum: 내가 "응"이라고 한 하루 마무리 메모의 한 줄 요약
 */
@Command(name = "share", description = "팀 공유 켜기·끄기: 이 프로젝트의 주간 숫자(stats)와 스크럼 한 줄(scrum)을 kit-team 브랜치로 팀원과 나눈다")
public class ShareCommand extends Common implements Callable<Integer> {

    static final List<String> KINDS = Arrays.asList("stats", "scrum", "tasks");
    private static final ObjectMapper JSON = new ObjectMapper();

    @Parameters(index = "0", arity = "0..1", description = "on, off, status (기본 status)")
    String action = "status";

    @Option(names = "--what", description = "켤 것: stats,scrum,tasks (기본 stats,scrum)")
    String what = "stats,scrum";

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        Path dir = ReviewCommand.repoRoot(Paths.get(project != null ? project : ".").toAbsolutePath().normalize());
        if (dir == null) {
            stdout.println("git 저장소가 아니에요");
            return 1;
        }
        if ("on".equals(action)) {
            List<String> kinds = new ArrayList<String>();
            for (String k : what.split(",")) {
                if (!KINDS.contains(k.trim())) {
                    stdout.println("알 수 없는 항목: " + k.trim() + " (stats, scrum, tasks)");
                    return 1;
                }
                kinds.add(k.trim());
            }
            if (kinds.contains(kit.ui.TaskSync.KIND) && "public".equals(kit.ui.TaskSync.visibility(dir))) {
                stdout.println("공개 저장소라 태스크 동기화(tasks)는 켤 수 없어요: 태스크 본문과 대화가 누구에게나 보여요");
                return 1;
            }
            set(env, dir, kinds);
            stdout.println("켰어요 (" + dir.getFileName() + "): " + String.join(", ", kinds) + " · 이름: " + member(env, dir));
            stdout.println("  올라가는 곳: 이 저장소 origin 의 " + TeamBranch.BRANCH + " 브랜치 (작업 브랜치·파일은 건드리지 않음)");
            if (kinds.contains("stats")) {
                stdout.println("  stats: 주간 숫자만 (자동 리뷰가 잡은 문제, 충돌 경고, 규칙이 된 교정, 스킬 사용·교정 수). 요청 원문·코드는 안 올라가요. 미리보기: kit report --share --dry-run");
            }
            if (kinds.contains("scrum")) {
                stdout.println("  scrum: 하루 마무리 메모에서 \"응\"이라고 한 것의 한 줄 요약만");
            }
            if (kinds.contains(kit.ui.TaskSync.KIND)) {
                stdout.println("  tasks: 키트 화면 태스크의 제목·본문·상태와 최근 대화 몇 개. 내 다른 PC에서 같은 저장소를 켜면 보여요 (팀원도 브랜치에서 볼 수 있어요)");
            }
            stdout.println("  끄기: kit share off");
            return 0;
        }
        if ("off".equals(action)) {
            set(env, dir, new ArrayList<String>());
            stdout.println("껐어요 (" + dir.getFileName() + "). 이미 올라간 기록은 " + TeamBranch.BRANCH + " 브랜치에 남아 있어요");
            return 0;
        }
        List<String> on = kinds(env, dir);
        stdout.println(dir.getFileName() + " 팀 공유: " + (on.isEmpty() ? "꺼짐 (켜기: kit share on)" : String.join(", ", on) + " · 이름: " + member(env, dir)));
        return 0;
    }

    static Path file(KitEnv env) {
        return env.kitDir().resolve("share.json");
    }

    static String key(Path dir) {
        return real(dir);
    }

    /** 같은 폴더를 같은 문자열로: 심볼릭 링크(macOS /var → /private/var)와 Windows 짧은 이름(RUNNER~1)을 실제 경로로 푼다 */
    public static String real(Path dir) {
        Path p = dir.toAbsolutePath().normalize();
        try {
            p = p.toRealPath();
        } catch (java.io.IOException | SecurityException e) {
            // 없는 경로는 그대로 비교
        }
        return p.toString().replace('\\', '/');
    }

    /** 이 프로젝트에서 켠 항목 */
    public static List<String> kinds(KitEnv env, Path dir) {
        List<String> out = new ArrayList<String>();
        try {
            Path f = file(env);
            if (!Files.isRegularFile(f)) {
                return out;
            }
            for (JsonNode k : JSON.readTree(f.toFile()).path(key(dir))) {
                out.add(k.asText());
            }
        } catch (IOException | RuntimeException ignored) {
            // 못 읽으면 꺼진 것으로 본다
        }
        return out;
    }

    static boolean on(KitEnv env, Path dir, String kind) {
        return kinds(env, dir).contains(kind);
    }

    public static void set(KitEnv env, Path dir, List<String> kinds) throws IOException {
        Path f = file(env);
        ObjectNode root;
        try {
            root = Files.isRegularFile(f) ? (ObjectNode) JSON.readTree(f.toFile()) : JSON.createObjectNode();
        } catch (IOException | RuntimeException bad) {
            root = JSON.createObjectNode();
        }
        if (kinds.isEmpty()) {
            root.remove(key(dir));
        } else {
            ArrayNode a = root.putArray(key(dir));
            for (String k : kinds) {
                a.add(k);
            }
        }
        Files.createDirectories(f.getParent());
        Files.write(f, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root).getBytes(StandardCharsets.UTF_8));
    }

    /** 팀에 보일 내 이름: 키트 닉네임 → 이 저장소의 git user.name */
    static String member(KitEnv env, Path dir) throws IOException {
        String n = TeamCommand.myName(env);
        if (n == null || n.isEmpty()) {
            n = ReviewCommand.git(dir, "config", "user.name");
        }
        return n == null || n.trim().isEmpty() ? "unknown" : n.trim();
    }
}
