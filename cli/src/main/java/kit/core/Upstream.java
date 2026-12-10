package kit.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 키트 원본 저장소 (kit/upstream 파일). 팀 저장소는 원본을 복제한 것이라, 팀 관리자가 고칠 수 없는 키트 자체 오류는 원본으로 보낸다.
 * 파일이 없거나 "none"이면 설치한 저장소(origin)를 쓴다.
 */
public final class Upstream {

    private Upstream() {}

    /** 키트 오류를 올릴 GitHub 웹 주소. 원본이 따로 없으면 origin, GitHub가 아니면 null */
    public static String web(KitEnv env) {
        String up = configured(env);
        return up != null ? up : Git.githubWebUrl(Git.originUrl(env.repoDir()));
    }

    /** kit/upstream 에 적힌 원본 주소 (설치한 저장소와 같으면 null) */
    public static String configured(KitEnv env) {
        Path f = env.repoDir().resolve("kit").resolve("upstream");
        try {
            if (!Files.isRegularFile(f)) {
                return null;
            }
            for (String line : new String(Files.readAllBytes(f), StandardCharsets.UTF_8).split("\\R")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) {
                    continue;
                }
                if (t.equalsIgnoreCase("none")) {
                    return null;
                }
                String web = Git.githubWebUrl(t);
                String origin = Git.githubWebUrl(Git.originUrl(env.repoDir()));
                if (web == null || web.equalsIgnoreCase(origin)) {
                    return null;
                }
                return web.replaceAll("/+$", "");
            }
        } catch (Exception ignored) {
            // 읽지 못하면 origin 을 쓴다
        }
        return null;
    }

    /** "https://github.com/owner/name" → "owner/name" */
    public static String slug(String web) {
        return web == null ? null : web.replaceFirst("^https?://github\\.com/", "").replaceAll("/+$", "");
    }
}
