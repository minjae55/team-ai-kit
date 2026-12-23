package kit.command;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * 팀 학습 루프의 마지막 단계: 사람이 승인한 규칙 한 줄을 팀 저장소 AGENTS.md(없으면 CLAUDE.md)의 규칙 절에 넣는다.
 * 규칙 초안은 대화하던 AI가 교정을 보고 만들고, 사람이 "응"이라고 한 뒤에만 이 명령을 실행한다.
 * 파일만 고치고 커밋은 하지 않는다 (팀 규칙이라 PR로 팀원이 같이 보게).
 * 넣은 규칙은 팀원 AI가 읽고, 어기면 푸시 자동 리뷰(kit review)가 그 줄을 근거로 잡는다.
 */
@Command(name = "rule", description = "팀 규칙 한 줄을 프로젝트 AGENTS.md에 넣는다 (AI가 교정을 보고 초안을 만들고, 사람이 승인한 뒤)")
public class RuleCommand extends Common implements Callable<Integer> {

    @Option(names = "--add", required = true, description = "규칙 한 줄 (예: 예외를 catch해서 삼키지 않는다)")
    String rule;

    @Option(names = "--why", description = "이유 한 줄 (예: 실패한 주문이 성공으로 응답됨)")
    String why;

    @Option(names = "--project", description = "저장소 폴더 (기본: 지금 폴더)")
    String project;

    @Option(names = "--dry-run", description = "넣을 줄만 보여 주고 파일은 바꾸지 않는다")
    boolean dryRun;

    @Override
    public Integer call() throws Exception {
        String text = rule.trim().replaceAll("^[-*]\\s*", "").replaceAll("\\s+", " ");
        if (text.isEmpty()) {
            stdout.println("규칙이 비어 있어요");
            return 1;
        }
        Path dir = Paths.get(project != null ? project : ".").toAbsolutePath().normalize();
        String top = ReviewCommand.git(dir, "rev-parse", "--show-toplevel");
        if (!top.isEmpty()) {
            dir = Paths.get(top);
        }
        Path file = target(dir);
        List<String> lines = Files.isRegularFile(file) ? new ArrayList<String>(Files.readAllLines(file, StandardCharsets.UTF_8))
                : new ArrayList<String>();
        if (contains(lines, text)) {
            stdout.println("이미 있는 규칙이에요: " + file.getFileName());
            return 0;
        }
        String line = "- " + text + (why == null || why.trim().isEmpty() ? "" : " (이유: " + why.trim() + ")");
        int at = insertAt(lines);
        if (at < 0) {   // 규칙 절이 없으면 끝에 만든다
            if (!lines.isEmpty() && !lines.get(lines.size() - 1).trim().isEmpty()) {
                lines.add("");
            }
            lines.add("## 팀 규칙");
            at = lines.size();
        }
        lines.add(at, line);
        int lineNo = at + 1;
        if (dryRun) {
            stdout.println(file.getFileName() + ":" + lineNo + " 에 넣을 줄: " + line);
            return 0;
        }
        Files.write(file, (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        Path log = env().kitDir().resolve("rules.log");
        Files.createDirectories(log.getParent());
        Files.write(log, (new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date()) + "\t" + dir.getFileName() + "\t" + text + "\n")
                .getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        stdout.println("넣었어요: " + file.getFileName() + ":" + lineNo + "  " + line);
        stdout.println("커밋은 하지 않았어요. 팀원이 같이 보도록 PR로 올리세요. 병합되면 팀원 AI가 이 규칙을 읽고, 어기면 푸시 자동 리뷰가 이 줄을 근거로 알려요");
        return 0;
    }

    /** AGENTS.md 가 있으면 거기, CLAUDE.md 만 있으면 CLAUDE.md("@AGENTS.md" 만 든 것은 AGENTS.md), 둘 다 없으면 AGENTS.md 를 만든다 */
    static Path target(Path dir) throws java.io.IOException {
        Path agents = dir.resolve("AGENTS.md");
        Path claude = dir.resolve("CLAUDE.md");
        if (Files.isRegularFile(agents) || !Files.isRegularFile(claude)) {
            return agents;
        }
        String c = new String(Files.readAllBytes(claude), StandardCharsets.UTF_8).trim();
        return c.startsWith("@") && !c.contains("\n") ? agents : claude;
    }

    static boolean contains(List<String> lines, String rule) {
        String want = norm(rule);
        for (String l : lines) {
            String n = norm(l.replaceAll("\\s*\\(이유:.*\\)\\s*$", ""));
            if (!want.isEmpty() && n.equals(want)) {
                return true;
            }
        }
        return false;
    }

    static String norm(String s) {
        return s.replaceAll("^\\s*[-*]\\s*", "").replaceAll("[\\s.`*]", "").toLowerCase();
    }

    /** "규칙"이 들어간 제목 절의 마지막 내용 줄 다음 (빈 줄·다음 제목 전). 없으면 -1 */
    static int insertAt(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            String h = lines.get(i);
            if (!h.matches("^#{1,4}\\s+.*규칙.*")) {
                continue;
            }
            int level = h.indexOf(' ');
            int end = lines.size();
            for (int j = i + 1; j < lines.size(); j++) {
                String l = lines.get(j);
                if (l.matches("^#{1,4}\\s+.*") && l.indexOf(' ') <= level) {
                    end = j;
                    break;
                }
            }
            int last = i;
            for (int j = i + 1; j < end; j++) {
                if (!lines.get(j).trim().isEmpty()) {
                    last = j;
                }
            }
            return last + 1;
        }
        return -1;
    }
}
