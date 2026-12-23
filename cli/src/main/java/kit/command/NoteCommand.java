package kit.command;

import kit.core.KitEnv;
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
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/**
 * 하루 마무리 메모 (daily-wrap 스킬이 쓴다).
 * - --save: 표준 입력의 메모를 ~/.kit/notes/<프로젝트>/<날짜>.md 에 저장 (저장소 밖, 이 PC에만)
 * - --morning: 세션을 열 때(SessionStart) 오늘 이전 가장 최근 메모의 "내일 시작점"을 한 번 AI 맥락에 넣는다
 */
@Command(name = "note", description = "하루 마무리 메모: 저장(--save, 표준 입력)과 다음 날 아침 알림(--morning)")
public class NoteCommand extends Common implements Callable<Integer> {

    @Option(names = "--save", description = "표준 입력의 메모를 이 프로젝트의 오늘 메모로 저장")
    boolean save;

    @Option(names = "--morning", hidden = true, description = "SessionStart 훅: 지난 메모의 내일 시작점을 한 번 출력")
    boolean morning;

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    /** 테스트용: 오늘 날짜 (yyyy-MM-dd) */
    @Option(names = "--today", hidden = true)
    String today;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        Path dir = Paths.get(project != null ? project : ".").toAbsolutePath().normalize();
        Path root = ReviewCommand.repoRoot(dir);
        String name = (root != null ? root : dir).getFileName().toString();
        Path notes = env.kitDir().resolve("notes").resolve(name.replaceAll("[^\\w가-힣.-]+", "_"));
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
            return 0;
        }
        if (morning) {
            if (!Files.isDirectory(notes)) {
                return 0;
            }
            Path last = null;
            try (Stream<Path> s = Files.list(notes)) {
                for (Path p : (Iterable<Path>) s.filter(x -> x.getFileName().toString().matches("\\d{4}-\\d{2}-\\d{2}\\.md"))::iterator) {
                    String d = p.getFileName().toString().substring(0, 10);
                    if (d.compareTo(day) < 0 && (last == null || d.compareTo(last.getFileName().toString()) > 0)) {
                        last = p;
                    }
                }
            }
            if (last == null) {
                return 0;
            }
            String d = last.getFileName().toString().substring(0, 10);
            Path shown = notes.resolve(d + ".shown");
            if (Files.exists(shown)) {
                return 0;
            }
            List<String> start = section(new String(Files.readAllBytes(last), StandardCharsets.UTF_8), "내일");
            if (start.isEmpty()) {
                return 0;
            }
            stdout.println("[팀 AI 키트] 지난 메모(" + d + ", " + name + ") 내일 시작점: " + String.join(" / ", start) + " · 전체: " + last);
            Files.write(shown, new byte[0]);
            return 0;
        }
        stdout.println("사용법: kit note --save < 메모.md   (보통은 AI에게 \"오늘 마무리해줘\"라고 하면 돼요)");
        return 0;
    }

    /** 제목에 word 가 든 절의 목록 줄 (최대 3개, 앞의 기호·번호는 뗌) */
    static List<String> section(String md, String word) {
        List<String> out = new ArrayList<String>();
        boolean in = false;
        for (String line : md.split("\n")) {
            if (line.startsWith("#")) {
                in = line.contains(word);
                continue;
            }
            String t = line.trim().replaceFirst("^([-*]|\\d+[.)])\\s*", "");
            if (in && !t.isEmpty() && out.size() < 3) {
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
