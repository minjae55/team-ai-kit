package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

/**
 * 내 PR에 달린 자동 리뷰(kit-pr-review 워크플로) 알림. 리뷰는 GitHub PR 화면에 있고, 세션을 열 때 새로 달린 것만 한 줄로 알려 준다.
 * gh 로 읽기만 한다 (gh 로그인이 없으면 조용히 넘어감).
 */
@Command(name = "pr-notes", description = "내 열린 PR에 새로 달린 자동 리뷰 코멘트를 한 줄씩 보여 준다 (gh 필요)")
public class PrNotesCommand extends Common implements Callable<Integer> {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    @Option(names = "--auto", hidden = true, description = "SessionStart 훅: 지난번 이후 새로 달린 것만, 없으면 조용히")
    boolean auto;

    @Override
    public Integer call() throws Exception {
        if (auto && System.getenv("KIT_EVAL_FIXTURES") != null) {
            return 0;
        }
        KitEnv env = env();
        Path dir = ReviewCommand.repoRoot(Paths.get(project != null ? project : ".").toAbsolutePath().normalize());
        if (dir == null) {
            if (!auto) {
                stdout.println("git 저장소가 아니에요");
            }
            return auto ? 0 : 1;
        }
        Path mark = env.kitDir().resolve("reviews").resolve("pr-seen-" + TeamBranch.safe(dir.getFileName().toString()));
        String since = auto && Files.exists(mark) ? new String(Files.readAllBytes(mark), StandardCharsets.UTF_8).trim() : "";
        String list = gh(dir, "pr", "list", "--author", "@me", "--state", "open", "--json", "number,title,url", "--limit", "10");
        if (list == null) {
            if (!auto) {
                stdout.println("gh 로 PR을 읽지 못했어요 (gh 설치·로그인 확인: gh auth status)");
            }
            return 0;
        }
        String newest = since;
        List<String> out = new ArrayList<String>();
        for (JsonNode pr : JSON.readTree(list)) {
            String view = gh(dir, "pr", "view", pr.path("number").asText(), "--json", "comments");
            if (view == null) {
                continue;
            }
            for (JsonNode c : JSON.readTree(view).path("comments")) {
                String who = c.path("author").path("login").asText("").toLowerCase();
                String at = c.path("createdAt").asText("");
                if (!(who.contains("claude") || who.equals("github-actions"))) {
                    continue;
                }
                if (at.compareTo(newest) > 0) {
                    newest = at;
                }
                if (!since.isEmpty() && at.compareTo(since) <= 0) {
                    continue;
                }
                out.add("#" + pr.path("number").asText() + " " + pr.path("title").asText() + " — " + firstLine(c.path("body").asText("")) + " · " + pr.path("url").asText());
            }
        }
        if (!newest.isEmpty()) {
            Files.createDirectories(mark.getParent());
            Files.write(mark, newest.getBytes(StandardCharsets.UTF_8));
        }
        if (out.isEmpty()) {
            if (!auto) {
                stdout.println("내 열린 PR에 자동 리뷰 코멘트가 없어요");
            }
            return 0;
        }
        for (String l : out.subList(0, Math.min(3, out.size()))) {
            stdout.println("[팀 AI 키트] 내 PR 자동 리뷰: " + l);
        }
        return 0;
    }

    /** 제목·기호를 뺀 첫 내용 줄 (최대 120자) */
    static String firstLine(String body) {
        for (String l : body.split("\\R")) {
            String t = l.trim().replaceFirst("^[#>*\\-\\s]+", "").trim();
            if (!t.isEmpty()) {
                return t.length() > 120 ? t.substring(0, 120) + "…" : t;
            }
        }
        return "(내용 없음)";
    }

    /** gh 실행 결과 (실패하면 null). 시험용으로 kit.gh / KIT_GH 로 바꿔 끼울 수 있다 */
    static String gh(Path dir, String... args) {
        String gh = System.getProperty("kit.gh", System.getenv("KIT_GH") != null ? System.getenv("KIT_GH") : "gh");
        List<String> cmd = new ArrayList<String>();
        cmd.add(gh);
        cmd.addAll(Arrays.asList(args));
        try {
            Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(false).start();
            p.getOutputStream().close();
            String out = readAll(p.getInputStream());
            if (!p.waitFor(20, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0 ? out : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
