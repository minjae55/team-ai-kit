package kit.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 키트 저장소에 GitHub 이슈를 올린다. 사람이 대화에서 "응"이라고 답한 뒤에만 부른다.
 * gh 가 로그인돼 있으면 바로 올리고, 아니면 내용이 채워진 이슈 링크를 돌려준다 (사람이 열어서 제출).
 */
public final class IssueSender {

    public static final class Result {
        public boolean created;   // gh 로 바로 올렸음
        public String url;        // 올린 이슈 주소, 또는 제출할 링크
        public String message = "";
    }

    private IssueSender() {}

    /** "owner/name". GitHub 저장소가 아니면 null */
    public static String repoSlug(KitEnv env) {
        String web = Git.githubWebUrl(Git.originUrl(env.repoDir()));
        if (web == null) {
            return null;
        }
        return web.replaceFirst("^https?://github\\.com/", "").replaceAll("/+$", "");
    }

    public static Result send(KitEnv env, String title, String body, String label, String fallbackUrl) {
        return send(repoSlug(env), title, body, label, fallbackUrl);
    }

    /** @param slug 올릴 저장소 "owner/name" (예: 키트 원본) */
    public static Result send(String slug, String title, String body, String label, String fallbackUrl) {
        Result r = new Result();
        if (slug == null) {
            r.message = "키트 저장소가 GitHub가 아니라 이슈를 올릴 수 없습니다";
            return r;
        }
        String gh = System.getProperty("kit.gh", System.getenv("KIT_GH") != null ? System.getenv("KIT_GH") : "gh");   // 시험용으로 바꿔 끼울 수 있게
        if (run(Arrays.asList(gh, "auth", "status"), null).code == 0) {
            List<String> cmd = new ArrayList<String>(Arrays.asList(gh, "issue", "create", "--repo", slug,
                    "--title", title, "--body-file", "-"));
            Out o = run(withLabel(cmd, label), body);
            if (o.code != 0 && label != null && o.text.toLowerCase().contains("label")) {
                o = run(cmd, body);   // 저장소에 라벨이 없으면 라벨 없이
            }
            if (o.code == 0) {
                String[] lines = o.text.trim().split("\\R");
                r.created = true;
                r.url = lines[lines.length - 1].trim();
                return r;
            }
            r.message = "gh 로 올리지 못했습니다: " + o.text.trim().replaceAll("\\s+", " ");
        }
        r.url = fallbackUrl;
        return r;
    }

    private static List<String> withLabel(List<String> cmd, String label) {
        List<String> c = new ArrayList<String>(cmd);
        if (label != null) {
            c.add("--label");
            c.add(label);
        }
        return c;
    }

    private static final class Out {
        int code = -1;
        String text = "";
    }

    private static Out run(List<String> cmd, String stdin) {
        Out o = new Out();
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            try (OutputStream in = p.getOutputStream()) {
                if (stdin != null) {
                    in.write(stdin.getBytes(StandardCharsets.UTF_8));
                }
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream out = p.getInputStream()) {
                byte[] b = new byte[4096];
                int n;
                while ((n = out.read(b)) > 0) {
                    buf.write(b, 0, n);
                }
            }
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                o.text = "시간 초과";
                return o;
            }
            o.code = p.exitValue();
            o.text = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            o.text = "gh 를 실행할 수 없습니다";   // gh 가 없는 PC
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return o;
    }
}
