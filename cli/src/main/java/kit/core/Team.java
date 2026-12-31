package kit.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 팀 정보 (키트 저장소의 kit/team.json). 저장소 하나 = 팀 하나이고, 이 파일이 없으면 "개인으로 쓰는 키트"다.
 * 관리자가 파일을 고쳐 기본 브랜치에 올리면, 팀원은 다음 sync(가져오기) 때 새 목록을 본다. 버전 태그를 기다리지 않는다.
 */
public final class Team {

    public static final String PATH = "kit/team.json";
    static final int MAX_NAME = 40;
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final class Member {
        public final String name;
        public final String github;
        public final boolean admin;

        public Member(String name, String github, boolean admin) {
            this.name = name;
            this.github = github == null ? "" : github;
            this.admin = admin;
        }
    }

    public String name;
    public final List<Member> members = new ArrayList<Member>();

    /** 받아 둔 키트 저장소의 팀 정보. 기본 브랜치 최신(origin/HEAD) → 지금 받아 둔 파일 순으로 찾고, 없으면 null(개인) */
    public static Team read(KitEnv env) {
        // 팀 저장소(두 번째 출처)가 있으면 그쪽의 team.json 이 우선이다
        if (Git.isRepo(env.teamRepoDir())) {
            for (String path : new String[]{"team.json", PATH}) {
                Team t = readAt(env.teamRepoDir(), path);
                if (t != null) {
                    return t;
                }
            }
        }
        return readAt(env.repoDir(), PATH);
    }

    /** 받아 둔 팀 저장소 폴더 하나의 팀 정보 (team.json, 없으면 kit/team.json). 없으면 null */
    public static Team readDir(Path dir) {
        for (String path : new String[]{"team.json", PATH}) {
            Team t = readFile(dir.resolve(path));
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    private static Team readAt(Path repo, String PATH) {
        if (!Git.isRepo(repo)) {
            return null;
        }
        try {
            Git.Result r = Git.runCached(repo, "show", "origin/HEAD:" + PATH);
            if (r.ok()) {
                return parse(r.out);
            }
        } catch (IOException | RuntimeException ignored) {
            // 아래에서 받아 둔 파일로
        }
        return readFile(repo.resolve(PATH));
    }

    public static Team readFile(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static Team parse(String text) throws IOException {
        JsonNode n = JSON.readTree(text);
        Team t = new Team();
        t.name = n.path("name").asText("").trim();
        for (JsonNode m : n.path("members")) {
            String name = m.path("name").asText("").trim();
            if (!name.isEmpty()) {
                t.members.add(new Member(name, m.path("github").asText(""), "admin".equals(m.path("role").asText(""))));
            }
        }
        return t;
    }

    public void write(Path file) throws IOException {
        ObjectNode o = JSON.createObjectNode();
        o.put("name", name);
        ArrayNode arr = o.putArray("members");
        for (Member m : members) {
            ObjectNode e = arr.addObject();
            e.put("name", m.name);
            if (!m.github.isEmpty()) {
                e.put("github", m.github);
            }
            e.put("role", m.admin ? "admin" : "member");
        }
        Files.createDirectories(file.getParent());
        Files.write(file, (JSON.writerWithDefaultPrettyPrinter().writeValueAsString(o) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    public Member find(String name) {
        if (name == null) {
            return null;
        }
        for (Member m : members) {
            if (m.name.equalsIgnoreCase(name.trim())) {
                return m;
            }
        }
        return null;
    }

    public List<Member> admins() {
        List<Member> a = new ArrayList<Member>();
        for (Member m : members) {
            if (m.admin) {
                a.add(m);
            }
        }
        return a;
    }

    /** 닉네임은 앞뒤 공백을 빼고 1~40자, 제어 문자 없이 */
    public static String cleanName(String name) {
        String n = name == null ? "" : name.trim().replaceAll("[\\p{Cntrl}]", "");
        if (n.isEmpty() || n.length() > MAX_NAME) {
            throw new IllegalArgumentException("이름은 1~" + MAX_NAME + "자로 적어 주세요");
        }
        return n;
    }

    /** GitHub 아이디는 비워 두거나 영문·숫자·하이픈 (앞의 @는 뗀다) */
    public static String cleanGithub(String github) {
        String g = github == null ? "" : github.trim().replaceFirst("^@", "");
        if (!g.isEmpty() && !g.matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})")) {
            throw new IllegalArgumentException("GitHub 아이디가 올바르지 않습니다: " + github);
        }
        return g;
    }
}
