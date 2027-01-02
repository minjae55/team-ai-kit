package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.Git;
import kit.core.KitEnv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 화면의 온보딩(팀 만들기·참여)이 쓰는 GitHub 작업. 모두 gh CLI로 하고, 키트는 토큰을 직접 다루지 않는다.
 * 팀 설정 저장소 = 팀 스킬(skills/)·팀 원칙(context/AGENTS.md)·팀 정보(team.json)만 담는 저장소 (kit team source 로 연결).
 * 개발 프로젝트 저장소는 읽지도 고치지도 않는다. 저장소 생성·초대 수락처럼 GitHub에 남는 일은 사람이 화면에서 확인한 뒤에만 불린다.
 */
public class TeamSetup {

    static final Pattern REPO = Pattern.compile("^([A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/)?[A-Za-z0-9._-]{1,100}$");
    static final Pattern USER = Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$");
    private static final Pattern FULL = Pattern.compile("^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$");

    private final KitEnv env;
    private final GitHubWork hub;

    public TeamSetup(KitEnv env) {
        this(env, new GitHubWork());
    }

    TeamSetup(KitEnv env, GitHubWork hub) {
        this.env = env;
        this.hub = hub;
    }

    /** gh 설치·로그인 상태. login 이 null 이면 로그인 안 됨 */
    public Map<String, Object> github() {
        GitHubWork.Out o = hub.gh(null, "api", "user", "--jq", ".login");
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        boolean installed = o.code >= 0;
        m.put("installed", installed);
        String login = o.ok() ? o.text.trim() : "";
        m.put("login", USER.matcher(login).matches() ? login : null);
        if (!installed) {
            m.put("hint", "gh(GitHub CLI)가 없어요. https://cli.github.com 에서 설치한 뒤 터미널에서 gh auth login 을 실행하세요");
        } else if (m.get("login") == null) {
            m.put("hint", "터미널에서 gh auth login 으로 GitHub에 로그인하면 이 화면이 자동으로 확인해요");
        }
        if (m.get("login") != null) {   // 새 팀 공유 공간을 만들 수 있는 곳: 내 계정 + 속한 조직
            GitHubWork.Out orgs = hub.gh(null, "api", "user/orgs", "--jq", ".[].login");
            List<String> list = new ArrayList<String>();
            for (String l : orgs.ok() && orgs.text != null ? orgs.text.split("\\R") : new String[0]) {
                if (USER.matcher(l.trim()).matches()) {
                    list.add(l.trim());
                }
            }
            m.put("orgs", list);
        }
        return m;
    }

    /** 나에게 온 GitHub 저장소 초대 (팀 관리자가 팀 설정 저장소에 나를 초대하면 여기 보인다) */
    public List<Map<String, Object>> invites() throws IOException {
        GitHubWork.Out o = hub.gh(null, "api", "/user/repository_invitations");
        if (!o.ok()) {
            throw new IllegalArgumentException("받은 초대를 읽지 못했어요: " + firstLine(o.text));
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (JsonNode n : WorkspaceStore.JSON.readTree(o.text)) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", n.path("id").asLong());
            m.put("repo", n.path("repository").path("full_name").asText(""));
            m.put("url", n.path("repository").path("html_url").asText(""));
            m.put("from", n.path("inviter").path("login").asText(""));
            m.put("created", n.path("created_at").asText(""));
            m.put("expired", n.path("expired").asBoolean(false));
            out.add(m);
        }
        return out;
    }

    /** 초대를 받고, 그 저장소 주소를 돌려준다 (연결은 부르는 쪽이 kit team source 로) */
    public String accept(long id) throws IOException {
        String repo = null;
        for (Map<String, Object> i : invites()) {
            if (Long.valueOf(id).equals(i.get("id"))) {
                repo = (String) i.get("repo");
            }
        }
        if (repo == null || !FULL.matcher(repo).matches()) {
            throw new IllegalArgumentException("그 초대를 찾지 못했어요. 이미 처리됐거나 만료됐을 수 있어요");
        }
        GitHubWork.Out o = hub.gh(null, "api", "-X", "PATCH", "/user/repository_invitations/" + id);
        if (!o.ok()) {
            throw new IllegalArgumentException("초대를 받지 못했어요: " + firstLine(o.text));
        }
        return cloneUrl(repo);
    }

    public void decline(long id) {
        GitHubWork.Out o = hub.gh(null, "api", "-X", "DELETE", "/user/repository_invitations/" + id);
        if (!o.ok()) {
            throw new IllegalArgumentException("초대를 거절하지 못했어요: " + firstLine(o.text));
        }
    }

    /** 새 비공개 팀 설정 저장소를 만들고 기본 파일(team.json, context/AGENTS.md, skills/README.md)을 올린다. 저장소 주소를 돌려준다 */
    public String createRepo(String repoName, String teamName, String adminName, String login) throws IOException {
        String name = repoName == null ? "" : repoName.trim();
        String team = teamName == null ? "" : teamName.trim();
        if (!REPO.matcher(name).matches()) {
            throw new IllegalArgumentException("저장소 이름은 영문·숫자·-·_·. 만 쓸 수 있어요 (예: team-ai-config 또는 조직/team-ai-config)");
        }
        if (team.isEmpty() || team.length() > 40) {
            throw new IllegalArgumentException("팀 이름을 1~40자로 적어 주세요");
        }
        if (login == null || !USER.matcher(login).matches()) {
            throw new IllegalArgumentException("GitHub에 먼저 로그인하세요 (터미널에서 gh auth login)");
        }
        String full = name.contains("/") ? name : login + "/" + name;
        GitHubWork.Out have = hub.gh(null, "api", "repos/" + full);
        if (have.ok()) {   // 지난번에 저장소만 만들고 멈춘 경우: 다시 만들지 않고 빠진 파일만 올린다
            if (!resumable(WorkspaceStore.JSON.readTree(have.text))) {
                throw new IllegalArgumentException("이미 사용 중인 저장소 이름입니다: " + full);
            }
        } else {
            GitHubWork.Out o = hub.gh(null, "repo", "create", full, "--private", "--description", DESCRIPTION);
            if (!o.ok()) {
                throw new IllegalArgumentException("저장소를 만들지 못했어요: " + firstLine(o.text));
            }
        }
        ObjectNode t = WorkspaceStore.JSON.createObjectNode();
        t.put("name", team);
        ObjectNode me = t.putArray("members").addObject();
        me.put("name", adminName == null || adminName.trim().isEmpty() ? login : adminName.trim());
        me.put("github", login);
        me.put("role", "admin");
        t.putArray("projects");
        putMissing(full, "team.json", pretty(t), "chore: 팀 정보 만들기");
        putMissing(full, "context/AGENTS.md", "# " + team + " 팀 원칙\n\n팀원 AI가 모든 프로젝트에서 읽는 팀 규칙을 한 줄씩 적어요.\n\n- \n", "docs: 팀 원칙 틀");
        putMissing(full, "skills/README.md", "# 팀 스킬\n\n`skills/<이름>/SKILL.md` 모양으로 팀 스킬을 넣으면 팀원 AI 도구에 자동으로 설치돼요.\n", "docs: 팀 스킬 폴더 안내");
        return cloneUrl(full);
    }

    static final String DESCRIPTION = "Team AI Kit 팀 설정 저장소 (팀 스킬·팀 원칙·팀 정보)";

    /** 키트가 만들다 멈춘 저장소인지: 키트가 단 설명이 있고 관리 권한이 있을 때만 이어서 만든다 (남의 저장소에 파일을 올리지 않게) */
    private static boolean resumable(JsonNode r) {
        return DESCRIPTION.equals(r.path("description").asText("")) && r.path("permissions").path("admin").asBoolean(false);
    }

    /** 이미 있는 파일은 두고 없는 파일만 올린다 (다시 시도해도 같은 결과) */
    private void putMissing(String full, String path, String content, String message) {
        if (!hub.gh(null, "api", "repos/" + full + "/contents/" + path).ok()) {
            putFile(full, path, content, message, null);
        }
    }

    /** 화면이 고른 팀에서 내가 팀장(team.json role=admin)인지 서버에서 확인한다. 화면에서 버튼을 숨기는 것만으로 막지 않는다 */
    public void requireAdmin(String full, String login) throws IOException {
        Remote f = teamFile(full);
        if (login != null && f != null) {
            for (JsonNode m : f.json.path("members")) {
                if (login.equalsIgnoreCase(m.path("github").asText("")) && "admin".equals(m.path("role").asText(""))) {
                    return;
                }
            }
        }
        throw new IllegalArgumentException("팀장만 할 수 있어요");
    }

    /** 팀 정보에 나를 넣는다 (이미 있으면 그대로). 쓰기 권한이 없으면 false */
    public boolean addMember(String full, String name, String github, boolean admin) throws IOException {
        Remote f = teamFile(full);
        if (f == null) {
            return false;
        }
        ArrayNode members = f.json.has("members") && f.json.get("members").isArray() ? (ArrayNode) f.json.get("members") : f.json.putArray("members");
        for (JsonNode m : members) {
            if (m.path("name").asText("").equalsIgnoreCase(name) || (!github.isEmpty() && m.path("github").asText("").equalsIgnoreCase(github))) {
                return true;
            }
        }
        ObjectNode e = members.addObject();
        e.put("name", name);
        if (!github.isEmpty()) {
            e.put("github", github);
        }
        e.put("role", admin ? "admin" : "member");
        return tryPut(full, f, "chore: 팀원 추가 (" + name + ")");
    }

    /** 팀이 다루는 개발 프로젝트 목록(team.json "projects")에 저장소 주소를 더한다. 프로젝트 저장소 자체는 건드리지 않는다 */
    public boolean addProject(String full, String projectUrl) throws IOException {
        String url = projectUrl == null ? "" : projectUrl.trim();
        if (url.isEmpty()) {
            return false;
        }
        String gh = fullName(url);
        if (gh != null) {   // GitHub 주소는 어떤 모양으로 붙여 넣어도 같은 주소로 적는다 (중복·이름 잘못 읽기 방지)
            url = "https://github.com/" + gh;
        }
        if (!url.matches("^(https://|git@)[^\\s]+$")) {
            throw new IllegalArgumentException("프로젝트 저장소 주소는 https:// 또는 git@ 로 시작해야 해요");
        }
        Remote f = teamFile(full);
        if (f == null) {
            return false;
        }
        ArrayNode list = f.json.has("projects") && f.json.get("projects").isArray() ? (ArrayNode) f.json.get("projects") : f.json.putArray("projects");
        for (JsonNode p : list) {
            if (p.path("url").asText("").equalsIgnoreCase(url)) {
                return true;
            }
        }
        String name = url.replaceAll("\\.git$", "").replaceAll(".*[/:]", "");
        list.addObject().put("name", name).put("url", url);
        return tryPut(full, f, "chore: 팀 프로젝트 추가 (" + name + ")");
    }

    /** (관리자) 팀 설정 저장소에 GitHub 사용자를 초대한다. 받은 사람은 온보딩의 "받은 팀 초대"에서 수락한다 */
    public void invite(String full, String user) {
        String u = user == null ? "" : user.trim().replaceFirst("^@", "");
        if (!USER.matcher(u).matches()) {
            throw new IllegalArgumentException("GitHub 아이디를 확인해 주세요");
        }
        GitHubWork.Out o = hub.gh(null, "api", "-X", "PUT", "repos/" + full + "/collaborators/" + u, "-f", "permission=push");
        if (!o.ok()) {
            throw new IllegalArgumentException("초대하지 못했어요 (팀 설정 저장소 관리자만 초대할 수 있어요): " + firstLine(o.text));
        }
    }

    /** 처음 연결한 팀 설정 저장소의 owner/name. GitHub 저장소가 아니거나 연결이 없으면 null */
    public String connectedRepo() {
        List<String> all = connectedRepos();
        return all.isEmpty() ? null : all.get(0);
    }

    /** 연결한 팀 설정 저장소 모두 (owner/name, 처음 연결한 팀부터) */
    public List<String> connectedRepos() {
        List<String> out = new ArrayList<String>();
        try {
            kit.core.LockFile lock = kit.core.LockFile.readOrNull(env.lockFile());
            if (lock != null) {
                List<String> urls = new ArrayList<String>();
                urls.add(lock.teamRepo);
                urls.addAll(lock.extraTeams);
                for (String u : urls) {
                    String f = fullName(u);
                    if (f != null && !out.contains(f)) {
                        out.add(f);
                    }
                }
            }
        } catch (IOException ignored) {
            // 설치 기록을 못 읽으면 연결한 팀이 없는 것으로 본다
        }
        return out;
    }

    /** 화면이 고른 팀이 내가 연결한 팀인지 확인한다 (다른 저장소에 초대·기록하지 않게) */
    public String requireConnected(String repo) {
        String f = fullName(repo);
        if (f == null || !connectedRepos().contains(f)) {
            throw new IllegalArgumentException("연결한 팀 설정 저장소가 아니에요: " + repo);
        }
        return f;
    }

    /** 팀원 초대 창의 GitHub 아이디 검색 (앞부분만 적어도 찾는다) */
    public List<Map<String, Object>> searchUsers(String q) throws IOException {
        String t = q == null ? "" : q.trim().replaceFirst("^@", "");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (!USER.matcher(t).matches()) {
            return out;
        }
        GitHubWork.Out o = hub.gh(null, "api", "search/users?q=" + t + "+in:login&per_page=6");
        if (!o.ok()) {
            throw new IllegalArgumentException("GitHub 사용자를 찾지 못했어요: " + firstLine(o.text));
        }
        for (JsonNode n : WorkspaceStore.JSON.readTree(o.text).path("items")) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("login", n.path("login").asText(""));
            out.add(m);
        }
        return out;
    }

    /** 팀 설정 저장소에 보냈지만 아직 수락 안 된 초대 */
    public List<Map<String, Object>> pendingInvites(String full) throws IOException {
        GitHubWork.Out o = hub.gh(null, "api", "repos/" + full + "/invitations");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (!o.ok()) {
            return out;   // 관리자가 아니면 볼 수 없다
        }
        for (JsonNode n : WorkspaceStore.JSON.readTree(o.text)) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", n.path("id").asLong());
            m.put("login", n.path("invitee").path("login").asText(""));
            m.put("created", n.path("created_at").asText(""));
            out.add(m);
        }
        return out;
    }

    public void cancelInvite(String full, long id) {
        GitHubWork.Out o = hub.gh(null, "api", "-X", "DELETE", "repos/" + full + "/invitations/" + id);
        if (!o.ok()) {
            throw new IllegalArgumentException("초대를 취소하지 못했어요: " + firstLine(o.text));
        }
    }

    /** 프로젝트 폴더의 GitHub 저장소(owner/name). 화면이 준 주소가 아니라 그 폴더의 git origin 에서 읽는다 */
    public static String projectRepo(String dir) {
        String url = (String) projectInfo(dir).get("url");
        String f = url.isEmpty() ? null : fullName(url);
        if (f == null || FULL.matcher(url.trim()).matches()) {
            throw new IllegalArgumentException(url.isEmpty() ? "git 저장소가 아니거나 origin 주소가 없는 프로젝트예요" : "GitHub 저장소가 아니에요: " + url);
        }
        return f;
    }

    /** 내가 이 저장소의 관리자인지 (협업자 초대는 관리자만 할 수 있다) */
    public boolean projectAdmin(String full) throws IOException {
        GitHubWork.Out info = hub.gh(null, "api", "repos/" + full);
        if (!info.ok()) {
            throw new IllegalArgumentException("저장소를 볼 수 없어요 (gh 로그인과 저장소 권한을 확인해 주세요): " + firstLine(info.text));
        }
        return WorkspaceStore.JSON.readTree(info.text).path("permissions").path("admin").asBoolean(false);
    }

    /** (저장소 관리자) 프로젝트 저장소에 GitHub 사용자를 쓰기 권한으로 초대한다 */
    public void inviteToProject(String full, String user) throws IOException {
        if (!projectAdmin(full)) {
            throw new IllegalArgumentException("이 저장소(" + full + ")의 관리자만 팀원을 초대할 수 있어요");
        }
        invite(full, user);
    }

    /** 고른 폴더의 저장소 주소(git origin)와 이름. 주소를 사람이 치지 않게 한다 */
    public static Map<String, Object> projectInfo(String dir) {
        java.nio.file.Path p = java.nio.file.Paths.get(dir == null ? "" : dir.trim()).toAbsolutePath().normalize();
        if (!java.nio.file.Files.isDirectory(p)) {
            throw new IllegalArgumentException("폴더가 없어요: " + dir);
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("path", p.toString());
        m.put("name", p.getFileName() == null ? p.toString() : p.getFileName().toString());
        String origin = Git.isRepo(p) ? Git.originUrl(p) : null;
        m.put("url", origin == null ? "" : origin);
        return m;
    }

    /** 저장소 주소(https·ssh·owner/name)를 owner/name 으로. 모르는 모양이면 null */
    static String fullName(String url) {
        if (url == null) {
            return null;
        }
        String u = url.trim();
        if (FULL.matcher(u).matches()) {
            return u;
        }
        String web = Git.githubWebUrl(u);
        if (web == null) {
            // 브라우저 주소창에서 복사한 주소: github.com/조직/저장소/tree/main?tab=… 처럼 뒤가 붙거나 https:// 가 없다
            String b = u.replaceAll("[?#].*$", "").replaceFirst("^https?://", "").replaceFirst("^www\\.", "");
            if (!b.startsWith("github.com/")) {
                return null;
            }
            String[] seg = b.substring("github.com/".length()).split("/");
            if (seg.length < 2) {
                return null;
            }
            web = "https://github.com/" + seg[0] + "/" + seg[1];
        }
        String f = web.replaceFirst("^https://github\\.com/", "").replaceAll("\\.git$", "");
        return FULL.matcher(f).matches() ? f : null;
    }

    /**
     * 화면에서 붙여 넣은 저장소 주소를 바로 확인한다. kind: team(팀장이 연결할 기존 팀 공유 공간) · join(참여할 팀) ·
     * project(개발 프로젝트) · new(새로 만들 이름). ok가 true여야 화면이 다음 단계를 열어 준다
     */
    public Map<String, Object> checkRepo(String input, String kind, String login) throws IOException {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        String in = input == null ? "" : input.trim();
        boolean isNew = "new".equals(kind), join = "join".equals(kind);
        String full = isNew && REPO.matcher(in).matches() ? (in.contains("/") ? in : login + "/" + in) : fullName(in);
        m.put("ok", false);
        if (full == null || (isNew && login == null && !in.contains("/"))) {
            m.put("message", isNew ? "저장소 이름은 영문·숫자·-·_·. 만 쓸 수 있어요"
                    : join ? "팀 정보를 찾을 수 없습니다. 팀 주소를 다시 확인해 주세요." : "저장소를 찾을 수 없습니다.");
            return m;
        }
        m.put("repo", full);
        GitHubWork.Out o = hub.gh(null, "api", "repos/" + full);
        if (isNew) {
            boolean resume = o.ok() && resumable(WorkspaceStore.JSON.readTree(o.text));
            m.put("ok", !o.ok() || resume);
            m.put("message", resume ? "지난번에 만들다 멈춘 저장소예요. 이어서 만들어요." : o.ok() ? "이미 사용 중인 저장소 이름입니다." : "사용 가능한 저장소 이름입니다.");
            return m;
        }
        if (!o.ok()) {   // GitHub은 접근 권한이 없는 비공개 저장소도 '없음'(404)으로 답한다
            boolean invited = false;
            if (join) {
                try {
                    for (Map<String, Object> i : invites()) {
                        invited |= full.equalsIgnoreCase(String.valueOf(i.get("repo"))) && !Boolean.TRUE.equals(i.get("expired"));
                    }
                } catch (IllegalArgumentException ignored) {
                    // 초대 목록을 못 읽으면 초대가 없는 것으로 본다
                }
            }
            m.put("invited", invited);
            m.put("message", invited ? "GitHub에서 팀 초대를 수락한 후 다시 참여해 주세요."
                    : o.text != null && o.text.contains("403") ? (join ? "아직 팀에 접근할 권한이 없습니다. 팀장에게 초대를 요청해 주세요." : "저장소에 접근할 권한이 없습니다.")
                    : join ? "팀 정보를 찾을 수 없습니다. 주소가 맞다면 아직 접근 권한이 없는 거예요. 팀장에게 초대를 요청해 주세요."
                    : "저장소를 찾을 수 없습니다. 비공개 저장소라면 접근 권한이 있는지 확인해 주세요.");
            return m;
        }
        JsonNode r = WorkspaceStore.JSON.readTree(o.text);
        String real = r.path("full_name").asText(full);
        boolean canWrite = r.path("permissions").path("push").asBoolean(false);
        m.put("repo", real);
        m.put("url", "https://github.com/" + real);
        m.put("private", r.path("private").asBoolean(false));
        m.put("canWrite", canWrite);
        if ("team".equals(kind) || join) {
            Remote f = teamFile(real);
            if (f == null) {
                m.put("message", join ? "팀 정보를 찾을 수 없습니다. 팀 주소를 다시 확인해 주세요." : "팀 설정이 없는 저장소입니다.");
                return m;
            }
            if ("team".equals(kind) && !canWrite) {   // 팀장으로 연결하려면 팀 정보를 고칠 수 있어야 한다
                m.put("message", "저장소에 접근할 권한이 없습니다. (쓰기 권한 필요)");
                return m;
            }
            if (join) {
                m.put("team", preview(real, f.json));
            }
        }
        m.put("ok", true);
        m.put("message", "연결 가능한 저장소입니다.");
        return m;
    }

    /** 참여 전에 보여 줄 팀 정보: 이름, 팀원 수, 프로젝트, 팀 스킬, 팀 원칙 유무 */
    private Map<String, Object> preview(String full, JsonNode team) throws IOException {
        Map<String, Object> t = new LinkedHashMap<String, Object>();
        t.put("name", team.path("name").asText(full));
        t.put("members", team.path("members").size());
        List<String> projects = new ArrayList<String>();
        for (JsonNode p : team.path("projects")) {
            projects.add(p.path("name").asText(p.path("url").asText("")));
        }
        t.put("projects", projects);
        List<String> skills = new ArrayList<String>();
        GitHubWork.Out o = hub.gh(null, "api", "repos/" + full + "/contents/skills");
        if (o.ok()) {
            JsonNode list = WorkspaceStore.JSON.readTree(o.text);
            for (JsonNode n : list.isArray() ? list : WorkspaceStore.JSON.createArrayNode()) {
                if ("dir".equals(n.path("type").asText(""))) {
                    skills.add(n.path("name").asText(""));
                }
            }
        }
        t.put("skills", skills);
        t.put("rules", hub.gh(null, "api", "repos/" + full + "/contents/context/AGENTS.md").ok());
        return t;
    }

    static String cloneUrl(String full) {
        return "https://github.com/" + full + ".git";
    }

    private static final class Remote {
        String path;
        String sha;
        ObjectNode json;
    }

    /** 저장소의 팀 정보 파일 (team.json, 없으면 kit/team.json) */
    private Remote teamFile(String full) throws IOException {
        for (String path : new String[]{"team.json", kit.core.Team.PATH}) {
            GitHubWork.Out o = hub.gh(null, "api", "repos/" + full + "/contents/" + path);
            if (!o.ok()) {
                continue;
            }
            JsonNode n = WorkspaceStore.JSON.readTree(o.text);
            String text = new String(Base64.getMimeDecoder().decode(n.path("content").asText("")), StandardCharsets.UTF_8);
            JsonNode j = WorkspaceStore.JSON.readTree(text.isEmpty() ? "{}" : text);
            if (j == null || !j.isObject()) {
                continue;
            }
            Remote r = new Remote();
            r.path = path;
            r.sha = n.path("sha").asText(null);
            r.json = (ObjectNode) j;
            return r;
        }
        return null;
    }

    private boolean tryPut(String full, Remote f, String message) throws IOException {
        try {
            putFile(full, f.path, pretty(f.json), message, f.sha);
            return true;
        } catch (IllegalArgumentException e) {
            return false;   // 쓰기 권한이 없는 팀원: 관리자가 kit team add 로 넣는다
        }
    }

    private void putFile(String full, String path, String content, String message, String sha) {
        List<String> args = new ArrayList<String>();
        args.add("api");
        args.add("-X");
        args.add("PUT");
        args.add("repos/" + full + "/contents/" + path);
        args.add("-f");
        args.add("message=" + message);
        args.add("-f");
        args.add("content=" + Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)));
        if (sha != null) {
            args.add("-f");
            args.add("sha=" + sha);
        }
        GitHubWork.Out o = hub.gh(null, args.toArray(new String[0]));
        if (!o.ok()) {
            throw new IllegalArgumentException(path + " 을 올리지 못했어요: " + firstLine(o.text));
        }
    }

    private static String pretty(JsonNode n) throws IOException {
        return WorkspaceStore.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(n).replace("\r\n", "\n") + "\n";   // 운영체제가 달라도 같은 줄바꿈
    }

    private static String firstLine(String s) {
        String t = s == null ? "" : s.trim();
        return t.isEmpty() ? "(출력 없음)" : t.split("\\R")[0];
    }
}
