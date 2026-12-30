package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;

import kit.core.Git;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Workspace의 GitHub 연동: 나한테 배정된 Issue 읽기, PR 만들기. 업무·리뷰·권한은 GitHub에 두고 키트는 gh 로 읽고 쓰기만 한다.
 * 테스트는 하위 클래스로 바꿔 끼우거나 kit.gh / KIT_GH 로 가짜 gh 를 쓴다.
 */
public class GitHubWork {

    public static final class Issue {
        public int number;
        public String title = "";
        public String body = "";
        public String url = "";
        public List<String> labels = new ArrayList<String>();
    }

    static final class Out {
        int code = -1;
        String text = "";

        boolean ok() {
            return code == 0;
        }
    }

    /** dir 저장소(origin)에서 나한테 배정된 열린 Issue */
    public List<Issue> myIssues(Path dir) throws IOException {
        requireGithub(dir);
        Out o = gh(dir, "issue", "list", "--assignee", "@me", "--state", "open", "--limit", "50", "--json", "number,title,body,url,labels");
        if (!o.ok()) {
            throw new IllegalArgumentException("Issue를 읽지 못했어요. gh 설치·로그인을 확인하세요 (gh auth status): " + firstLine(o.text));
        }
        List<Issue> out = new ArrayList<Issue>();
        for (JsonNode n : WorkspaceStore.JSON.readTree(o.text)) {
            out.add(issue(n));
        }
        return out;
    }

    public Issue issue(Path dir, int number) throws IOException {
        requireGithub(dir);
        Out o = gh(dir, "issue", "view", String.valueOf(number), "--json", "number,title,body,url,labels");
        if (!o.ok()) {
            throw new IllegalArgumentException("Issue #" + number + "를 읽지 못했어요: " + firstLine(o.text));
        }
        return issue(WorkspaceStore.JSON.readTree(o.text));
    }

    public boolean loggedIn(Path dir) {
        return gh(dir, "auth", "status").ok();
    }

    /** PR을 만들고 주소를 돌려준다. 본문은 파일로 넘긴다 (줄바꿈·따옴표가 셸을 거치지 않게) */
    public String createPr(Path dir, String base, String head, String title, String body) throws IOException {
        Path f = Files.createTempFile("kit-pr-", ".md");
        try {
            Files.write(f, body.getBytes(StandardCharsets.UTF_8));
            Out o = gh(dir, "pr", "create", "--base", base, "--head", head, "--title", title, "--body-file", f.toString());
            if (!o.ok()) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("https://github\\.com/\\S+/pull/\\d+").matcher(o.text);
                if (o.text.contains("already exists") && m.find()) {   // 이 브랜치의 PR이 이미 열려 있으면 그 PR을 쓴다
                    return m.group();
                }
                throw new IllegalArgumentException("PR을 만들지 못했어요: " + firstLine(o.text));
            }
            String[] lines = o.text.trim().split("\\R");
            return lines[lines.length - 1].trim();
        } finally {
            Files.deleteIfExists(f);
        }
    }

    /** gh 없이 브라우저에서 내용을 확인하고 만들 수 있는 PR 링크. GitHub 저장소가 아니면 null */
    public static String compareUrl(Path dir, String base, String head, String title, String body) {
        String web = Git.githubWebUrl(Git.originUrl(dir));
        if (web == null) {
            return null;
        }
        String b = body.length() > 6000 ? body.substring(0, 6000) + "\n…" : body;   // 주소 길이 제한
        try {
            return web + "/compare/" + base + "..." + head + "?expand=1&title=" + URLEncoder.encode(title, "UTF-8")
                    + "&body=" + URLEncoder.encode(b, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    static void requireGithub(Path dir) {
        if (Git.githubWebUrl(Git.originUrl(dir)) == null) {
            throw new IllegalArgumentException("이 폴더의 origin이 GitHub 저장소가 아니에요");
        }
    }

    private static Issue issue(JsonNode n) {
        Issue i = new Issue();
        i.number = n.path("number").asInt();
        i.title = n.path("title").asText("");
        i.body = n.path("body").asText("");
        i.url = n.path("url").asText("");
        for (JsonNode l : n.path("labels")) {
            i.labels.add(l.path("name").asText(""));
        }
        return i;
    }

    static Map<String, Object> view(Issue i) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("number", i.number);
        m.put("title", i.title);
        m.put("url", i.url);
        m.put("labels", i.labels);
        String b = i.body.replaceAll("\\s+", " ").trim();
        m.put("excerpt", b.length() > 160 ? b.substring(0, 160) + "…" : b);
        return m;
    }

    private static String firstLine(String s) {
        String t = s == null ? "" : s.trim();
        return t.isEmpty() ? "(출력 없음)" : t.split("\\R")[0];
    }

    Out gh(Path dir, String... args) {
        String gh = System.getProperty("kit.gh", System.getenv("KIT_GH") != null ? System.getenv("KIT_GH") : "gh");
        List<String> cmd = new ArrayList<String>();
        cmd.add(gh);
        cmd.addAll(Arrays.asList(args));
        Out o = new Out();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            if (dir != null) {
                pb.directory(dir.toFile());
            }
            pb.environment().put("GH_PROMPT_DISABLED", "1");
            Process p = pb.start();
            p.getOutputStream().close();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) {
                    buf.write(b, 0, n);
                }
            }
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                o.text = "gh 시간 초과";
                return o;
            }
            o.code = p.exitValue();
            o.text = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            o.text = "gh 를 실행할 수 없어요 (설치 확인: https://cli.github.com)";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            o.text = "중단됨";
        }
        return o;
    }
}
