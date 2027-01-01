package kit.command;

import kit.core.KitEnv;
import kit.core.TeamBranch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/**
 * 하루 마무리 메모 (daily-wrap 스킬이 쓴다). 사람이 먼저 "여기까지 했어"라고 하지 않아도 키트가 먼저 묻는다.
 * - --save: 표준 입력의 메모를 ~/.kit/notes/<프로젝트>/<날짜>.md 에 저장 (저장소 밖, 이 PC에만)
 * - --evening: 저녁 대화 훅. 오늘 내 커밋이 있고 메모가 없으면 "마무리 메모 남길까요?"를 묻게 하는 줄을 하루 한 번 낸다 (fix 커밋이 있으면 트러블슈팅 기록도)
 * - --morning: 세션을 열 때. 지난 메모의 "내일 시작점"을 한 번 알린다. 메모 없이 지나간 날이 있으면 git 으로 초안을 만들어 남길지 묻게 한다
 * - --accept <날짜>: 그 날의 git 초안을 메모로 확정
 * - --share [--day] [--plan]: 메모(한 일·남은 일)와 오늘 할 일을 팀 스크럼(kit-team 브랜치)에 올린다. kit share on 이 필요
 */
@Command(name = "note", description = "하루 마무리 메모: 저장(--save), 저녁에 묻기(--evening), 다음 날 아침 알림·초안(--morning), 초안 확정(--accept), 팀 스크럼에 올리기(--share)")
public class NoteCommand extends Common implements Callable<Integer> {

    @Option(names = "--save", description = "표준 입력의 메모를 이 프로젝트의 오늘 메모로 저장")
    boolean save;

    @Option(names = "--morning", hidden = true, description = "SessionStart 훅: 지난 메모의 내일 시작점, 또는 메모 없이 지나간 날의 git 초안을 한 번 출력")
    boolean morning;

    @Option(names = "--evening", hidden = true, description = "저녁 대화 훅: 오늘 커밋이 있고 메모가 없으면 마무리할지 묻게 한다 (하루 한 번)")
    boolean evening;

    @Option(names = "--accept", description = "그 날(yyyy-MM-dd)의 git 초안을 메모로 확정")
    String accept;

    @Option(names = "--share", description = "메모와 오늘 할 일을 팀 스크럼(kit-team 브랜치)에 올린다")
    boolean share;

    @Option(names = "--day", description = "--share 할 메모의 날짜 (기본: 오늘 메모, 없으면 가장 최근 메모)")
    String shareDay;

    @Option(names = "--plan", description = "--share 와 함께: 오늘 할 일 한 줄 (기본: 메모의 내일 시작점)")
    String plan;

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    /** 테스트용: 오늘 날짜 (yyyy-MM-dd) */
    @Option(names = "--today", hidden = true)
    String today;

    @Override
    public Integer call() throws Exception {
        if ((morning || evening) && System.getenv("KIT_EVAL_FIXTURES") != null) {
            return 0;
        }
        KitEnv env = env();
        Path dir = Paths.get(project != null ? project : ".").toAbsolutePath().normalize();
        Path root = ReviewCommand.repoRoot(dir);
        String name = (root != null ? root : dir).getFileName().toString();
        Path notes = notesDir(env, name);
        String day = today != null ? today : new SimpleDateFormat("yyyy-MM-dd").format(new Date());
        if (save) {
            String text = new String(readAll(System.in), StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) {
                stdout.println("저장할 메모가 비어 있어요");
                return 1;
            }
            Files.createDirectories(notes);
            Path f = notes.resolve(day + ".md");
            Files.write(f, (text + "\n").getBytes(StandardCharsets.UTF_8));
            Files.deleteIfExists(notes.resolve(day + ".shown"));
            stdout.println("저장했어요: " + f + " (내일 이 프로젝트에서 AI 세션을 열면 '내일 시작점'을 맨 앞에 보여 드려요)");
            if (root != null && ShareCommand.on(env, root, "scrum")) {
                stdout.println("팀 스크럼 공유가 켜져 있어요. 올리려면: kit note --share");
            }
            return 0;
        }
        if (evening) {
            return root == null ? 0 : evening(env, root, notes, day);
        }
        if (accept != null) {
            Path draft = notes.resolve(accept + ".draft.md");
            if (!Files.isRegularFile(draft)) {
                stdout.println(accept + " 초안이 없어요");
                return 1;
            }
            Path f = notes.resolve(accept + ".md");
            Files.move(draft, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            stdout.println("메모로 남겼어요: " + f);
            return 0;
        }
        if (share) {
            return root == null ? 1 : share(env, root, notes, day);
        }
        if (morning) {
            if (morningNote(notes, name, day)) {
                return 0;
            }
            if (root != null) {
                morningDraft(root, notes, name, day);
            }
            return 0;
        }
        stdout.println("사용법: kit note --save < 메모.md   (보통은 AI에게 \"오늘 마무리해줘\"라고 하면 돼요)");
        return 0;
    }

    static Path notesDir(KitEnv env, String project) {
        return env.kitDir().resolve("notes").resolve(project.replaceAll("[^\\w가-힣.-]+", "_"));
    }

    /** 지난 메모의 내일 시작점 (예전 동작 그대로). 알렸으면 true */
    boolean morningNote(Path notes, String name, String day) throws IOException {
        if (!Files.isDirectory(notes)) {
            return false;
        }
        Path last = latestBefore(notes, day);
        if (last == null) {
            return false;
        }
        String d = last.getFileName().toString().substring(0, 10);
        Path shown = notes.resolve(d + ".shown");
        if (Files.exists(shown)) {
            return false;
        }
        List<String> start = section(new String(Files.readAllBytes(last), StandardCharsets.UTF_8), "내일");
        if (start.isEmpty()) {
            return false;
        }
        stdout.println("[팀 AI 키트] 지난 메모(" + d + ", " + name + ") 내일 시작점: " + String.join(" / ", start) + " · 전체: " + last);
        Files.write(shown, new byte[0]);
        return true;
    }

    static Path latestBefore(Path notes, String day) throws IOException {
        Path last = null;
        if (!Files.isDirectory(notes)) {
            return null;
        }
        try (Stream<Path> s = Files.list(notes)) {
            for (Path p : (Iterable<Path>) s.filter(x -> x.getFileName().toString().matches("\\d{4}-\\d{2}-\\d{2}\\.md"))::iterator) {
                String d = p.getFileName().toString().substring(0, 10);
                if (d.compareTo(day) < 0 && (last == null || d.compareTo(last.getFileName().toString()) > 0)) {
                    last = p;
                }
            }
        }
        return last;
    }

    /** 오늘 이전에 내 커밋이 있었던 가장 최근 날 (최근 7일). 없으면 null */
    static String lastCommitDay(Path root, String day) throws IOException {
        String email = ReviewCommand.git(root, "config", "user.email");
        if (email.isEmpty()) {
            return null;
        }
        String since = LocalDate.parse(day).minusDays(7).toString();
        for (String d : ReviewCommand.git(root, "log", "--all", "--author=" + email, "--since=" + since + " 00:00", "--format=%ad", "--date=short").split("\n")) {
            if (!d.trim().isEmpty() && d.trim().compareTo(day) < 0) {
                return d.trim();
            }
        }
        return null;
    }

    /** 메모 없이 지나간 날이 있으면 git 으로 초안을 만들어 남길지 묻게 한다 (그 날마다 한 번) */
    void morningDraft(Path root, Path notes, String name, String day) throws IOException {
        String d = lastCommitDay(root, day);
        if (d == null || Files.exists(notes.resolve(d + ".md")) || Files.exists(notes.resolve(d + ".draft.shown"))) {
            return;
        }
        Draft g = draft(root, d);
        if (g.commits.isEmpty()) {
            return;
        }
        Files.createDirectories(notes);
        Path f = notes.resolve(d + ".draft.md");
        Files.write(f, g.markdown(d, ReviewCommand.git(root, "rev-parse", "--abbrev-ref", "HEAD")).getBytes(StandardCharsets.UTF_8));
        Files.write(notes.resolve(d + ".draft.shown"), new byte[0]);
        stdout.println("[팀 AI 키트] 마무리 메모 없이 지나간 날(" + d + ", " + name + "): git 초안 — 한 일: " + String.join(" / ", first(g.commits, 3))
                + (g.left.isEmpty() ? "" : " · 남은 일: " + String.join(" / ", first(g.left, 3)))
                + " · 확정: kit note --accept " + d + " · 초안: " + f);
    }

    /** 저녁 대화 훅: 오늘 커밋이 있고 메모가 없으면 묻게 한다. 하루 한 번만 (물었다는 표시를 남김) */
    int evening(KitEnv env, Path root, Path notes, String day) throws IOException {
        Path asked = env.kitDir().resolve("notes").resolve(".asked").resolve(day + "-" + root.getFileName());
        if (Files.exists(asked)) {
            return 0;
        }
        Files.createDirectories(asked.getParent());
        Files.write(asked, new byte[0]);
        if (Files.exists(notes.resolve(day + ".md"))) {
            return 0;
        }
        Draft g = draft(root, day);
        if (g.commits.isEmpty()) {
            return 0;
        }
        StringBuilder b = new StringBuilder("[팀 AI 키트] 하루 마무리 제안: 오늘 이 저장소(" + root.getFileName() + ")에 커밋 " + g.commits.size() + "개");
        if (!g.left.isEmpty()) {
            b.append(", 커밋 안 한 파일 ").append(g.left.size()).append("개");
        }
        b.append(" — 마무리 메모(daily-wrap)를 남길지 물어보세요");
        if (!g.fixes.isEmpty()) {
            b.append(" · fix 커밋 ").append(g.fixes.size()).append("개(").append(String.join(" / ", first(g.fixes, 2)))
                    .append("): 트러블슈팅 기록(troubleshoot-log)으로도 남길지 함께 물어보세요");
        }
        stdout.println(b);
        return 0;
    }

    /** 메모를 팀 스크럼으로: scrum/<날짜>/<이름>.md (한 일·남은 일·오늘 할 일) */
    int share(KitEnv env, Path root, Path notes, String day) throws IOException {
        if (!ShareCommand.on(env, root, "scrum")) {
            stdout.println("이 프로젝트는 스크럼 공유가 꺼져 있어요. 먼저 kit share on");
            return 1;
        }
        Path note = shareDay != null ? notes.resolve(shareDay + ".md") : notes.resolve(day + ".md");
        if (!Files.isRegularFile(note) && shareDay == null) {
            note = latestBefore(notes, day);
        }
        if (note == null || !Files.isRegularFile(note)) {
            stdout.println("올릴 메모가 없어요. 먼저 \"오늘 마무리해줘\"로 메모를 남기세요");
            return 1;
        }
        String md = new String(Files.readAllBytes(note), StandardCharsets.UTF_8);
        String member = ShareCommand.member(env, root);
        List<String> done = section(md, "한 일");
        List<String> left = section(md, "남은");
        List<String> next = plan != null && !plan.trim().isEmpty() ? Collections.singletonList(plan.trim()) : section(md, "내일");
        String noteDay = note.getFileName().toString().substring(0, 10);
        StringBuilder b = new StringBuilder("## " + member + "\n");
        b.append("- 한 일(").append(noteDay).append("): ").append(done.isEmpty() ? "(없음)" : String.join(" / ", done)).append('\n');
        b.append("- 오늘 할 일: ").append(next.isEmpty() ? "(없음)" : String.join(" / ", next)).append('\n');
        if (!left.isEmpty()) {
            b.append("- 남은 일·막힌 것: ").append(String.join(" / ", left)).append('\n');
        }
        String path = "scrum/" + day + "/" + TeamBranch.safe(member) + ".md";
        new TeamBranch(root).put(Collections.singletonMap(path, b.toString()), member + ": " + day + " 스크럼");
        stdout.println("팀 스크럼에 올렸어요: " + TeamBranch.BRANCH + ":" + path + " (팀 전체 보기: kit scrum)");
        stdout.print(b);
        return 0;
    }

    /** git 기록으로 만든 그 날의 초안 */
    static final class Draft {
        final List<String> commits = new ArrayList<String>();
        final List<String> fixes = new ArrayList<String>();
        final List<String> left = new ArrayList<String>();

        String markdown(String day, String branch) {
            StringBuilder b = new StringBuilder("## 오늘 한 일 (" + day + ", " + branch + ")\n");
            for (String c : commits) {
                b.append("- ").append(c).append('\n');
            }
            b.append("\n## 남은 일\n");
            if (left.isEmpty()) {
                b.append("- 남은 일 없음\n");
            }
            for (String l : left) {
                b.append("- 커밋 안 한 변경: `").append(l).append("`\n");
            }
            b.append("\n## 내일 시작점\n");
            b.append(left.isEmpty() ? "1. (git 초안: 정해 주세요)\n" : "1. `" + left.get(0) + "` — 하다 만 변경부터\n");
            b.append("\n<!-- 키트가 git 기록으로 만든 초안이에요 (AI 호출 없음). 확정: kit note --accept " + day + " -->\n");
            return b.toString();
        }
    }

    static Draft draft(Path root, String day) throws IOException {
        Draft g = new Draft();
        String email = ReviewCommand.git(root, "config", "user.email");
        if (email.isEmpty()) {
            return g;
        }
        String next = LocalDate.parse(day).plusDays(1).toString();
        for (String s : ReviewCommand.git(root, "log", "--all", "--author=" + email, "--since=" + day + " 00:00", "--until=" + next + " 00:00", "--format=%s").split("\n")) {
            if (!s.trim().isEmpty() && !g.commits.contains(s.trim())) {
                g.commits.add(s.trim());
                if (s.trim().matches("^fix(\\(.*\\))?!?:.*")) {
                    g.fixes.add(s.trim());
                }
            }
        }
        for (String l : ReviewCommand.git(root, "diff", "--name-only", "HEAD").split("\n")) {   // 커밋 안 한 변경 (스테이징 포함)
            if (!l.trim().isEmpty()) {
                g.left.add(l.trim());
            }
        }
        return g;
    }

    static List<String> first(List<String> l, int n) {
        return l.size() <= n ? l : l.subList(0, n);
    }

    /** 제목에 word 가 든 절의 목록 줄 (최대 3개, 앞의 기호·번호는 뗌) */
    public static List<String> section(String md, String word) {
        List<String> out = new ArrayList<String>();
        boolean in = false;
        for (String line : md.split("\n")) {
            if (line.startsWith("#")) {
                in = line.contains(word);
                continue;
            }
            String t = line.trim().replaceFirst("^([-*]|\\d+[.)])\\s*", "");
            if (in && !t.isEmpty() && !t.startsWith("<!--") && out.size() < 3) {
                out.add(t);
            }
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }
}
