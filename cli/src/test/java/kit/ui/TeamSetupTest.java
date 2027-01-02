package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import kit.core.KitEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeamSetupTest {

    @TempDir Path tmp;

    /** 가짜 gh: 부른 명령을 기록하고, 저장소 파일은 메모리에 둔다 */
    static final class FakeGh extends GitHubWork {
        final List<String> calls = new ArrayList<String>();
        final Map<String, String> files = new LinkedHashMap<String, String>();
        final Map<String, String> repos = new LinkedHashMap<String, String>();
        final Map<String, String> raw = new LinkedHashMap<String, String>();   // 그대로 돌려줄 응답 (폴더 목록 등)
        String login = "minjae55";
        boolean installed = true;
        boolean canWrite = true;
        String invites = "[{\"id\":7,\"repository\":{\"full_name\":\"acme/team-ai-config\",\"html_url\":\"https://github.com/acme/team-ai-config\"},"
                + "\"inviter\":{\"login\":\"kim-lead\"},\"created_at\":\"2026-12-31T00:00:00Z\",\"expired\":false}]";

        @Override
        Out gh(Path dir, String... args) {
            String c = String.join(" ", args);
            calls.add(c);
            Out o = new Out();
            if (!installed) {
                return o;
            }
            o.code = 0;
            if (c.equals("api user --jq .login")) {
                if (login == null) {
                    o.code = 1;
                    o.text = "not logged in";
                } else {
                    o.text = login + "\n";
                }
            } else if (c.equals("api /user/repository_invitations")) {
                o.text = invites;
            } else if (c.startsWith("api search/users?q=")) {
                o.text = "{\"items\":[{\"login\":\"jisu\"},{\"login\":\"jisoo-dev\"}]}";
            } else if (c.equals("api repos/acme/team-ai-config/invitations")) {
                o.text = "[{\"id\":31,\"invitee\":{\"login\":\"hyun\"},\"created_at\":\"2026-12-30T00:00:00Z\"}]";
            } else if (args.length > 3 && "PUT".equals(args[2]) && args[3].contains("/contents/")) {
                if (!canWrite) {
                    o.code = 1;
                    o.text = "HTTP 403";
                    return o;
                }
                String content = Arrays.stream(args).filter(a -> a.startsWith("content=")).findFirst().get().substring(8);
                files.put(args[3].replaceFirst("^repos/", ""), new String(Base64.getDecoder().decode(content), StandardCharsets.UTF_8));
                o.text = "{}";
            } else if (args.length == 2 && args[1].matches("repos/[^/]+/[^/]+")) {   // 저장소 정보: repos 에 있는 것만 있다
                String r = repos.get(args[1].substring(6));
                o.code = r == null ? 1 : 0;
                o.text = r == null ? "HTTP 404" : r;
            } else if (args.length == 2 && raw.containsKey(args[1])) {
                o.text = raw.get(args[1]);
            } else if (args.length == 2 && args[1].contains("/contents/")) {
                String body = files.get(args[1].replaceFirst("^repos/", ""));
                if (body == null) {
                    o.code = 1;
                    o.text = "HTTP 404";
                } else {
                    o.text = "{\"sha\":\"abc\",\"content\":\"" + Base64.getMimeEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)).replace("\r\n", "\\n") + "\"}";
                }
            }
            return o;
        }
    }

    private TeamSetup setup(FakeGh gh) {
        return new TeamSetup(new KitEnv(tmp, "unused"), gh);
    }

    @Test
    void githubStatusReadsLoginOrExplainsWhatToDo() {
        FakeGh gh = new FakeGh();
        assertEquals("minjae55", setup(gh).github().get("login"));
        gh.login = null;
        Map<String, Object> out = setup(gh).github();
        assertNull(out.get("login"));
        assertTrue(String.valueOf(out.get("hint")).contains("gh auth login"));
        gh.installed = false;
        assertEquals(false, setup(gh).github().get("installed"));
    }

    @Test
    void invitesComeFromGithubRepositoryInvitations() throws Exception {
        List<Map<String, Object>> list = setup(new FakeGh()).invites();
        assertEquals(1, list.size());
        assertEquals("acme/team-ai-config", list.get(0).get("repo"));
        assertEquals("kim-lead", list.get(0).get("from"));
        assertEquals(7L, list.get(0).get("id"));
    }

    @Test
    void acceptOnlyKnownInvitationAndReturnsRepoUrl() throws Exception {
        FakeGh gh = new FakeGh();
        assertEquals("https://github.com/acme/team-ai-config.git", setup(gh).accept(7));
        assertTrue(gh.calls.contains("api -X PATCH /user/repository_invitations/7"));
        assertThrows(IllegalArgumentException.class, () -> setup(gh).accept(99), "목록에 없는 초대는 받지 않는다");
        assertFalse(gh.calls.contains("api -X PATCH /user/repository_invitations/99"));
    }

    @Test
    void createRepoMakesPrivateRepoWithTeamFiles() throws Exception {
        FakeGh gh = new FakeGh();
        String url = setup(gh).createRepo("team-ai-config", "결제팀", "민재", "minjae55");
        assertEquals("https://github.com/minjae55/team-ai-config.git", url);
        assertEquals("api repos/minjae55/team-ai-config", gh.calls.get(0), "만들기 전에 같은 이름이 있는지 본다");
        assertTrue(gh.calls.get(1).startsWith("repo create minjae55/team-ai-config --private"));
        JsonNode team = WorkspaceStore.JSON.readTree(gh.files.get("minjae55/team-ai-config/contents/team.json"));
        assertEquals("결제팀", team.path("name").asText());
        assertEquals("admin", team.path("members").get(0).path("role").asText());
        assertEquals("minjae55", team.path("members").get(0).path("github").asText());
        assertTrue(gh.files.containsKey("minjae55/team-ai-config/contents/context/AGENTS.md"));
        assertTrue(gh.files.containsKey("minjae55/team-ai-config/contents/skills/README.md"));
    }

    @Test
    void createRepoRejectsBadInputBeforeCallingGithub() {
        FakeGh gh = new FakeGh();
        assertThrows(IllegalArgumentException.class, () -> setup(gh).createRepo("bad name; rm", "팀", "민재", "minjae55"));
        assertThrows(IllegalArgumentException.class, () -> setup(gh).createRepo("ok", "", "민재", "minjae55"));
        assertThrows(IllegalArgumentException.class, () -> setup(gh).createRepo("ok", "팀", "민재", null));
        assertTrue(gh.calls.isEmpty());
    }

    @Test
    void addMemberAndProjectUpdateTeamJsonOnce() throws Exception {
        FakeGh gh = new FakeGh();
        TeamSetup ts = setup(gh);
        ts.createRepo("acme/team-ai-config", "결제팀", "민재", "minjae55");
        assertTrue(ts.addMember("acme/team-ai-config", "지수", "jisu", false));
        assertTrue(ts.addMember("acme/team-ai-config", "지수", "jisu", false));
        assertTrue(ts.addProject("acme/team-ai-config", "https://github.com/acme/shop.git"));
        assertTrue(ts.addProject("acme/team-ai-config", "https://github.com/acme/shop.git"));
        JsonNode team = WorkspaceStore.JSON.readTree(gh.files.get("acme/team-ai-config/contents/team.json"));
        assertEquals(2, team.path("members").size(), "같은 사람은 한 번만");
        assertEquals("member", team.path("members").get(1).path("role").asText());
        assertEquals(1, team.path("projects").size(), "같은 프로젝트는 한 번만");
        assertEquals("shop", team.path("projects").get(0).path("name").asText());
    }

    @Test
    void memberWithoutWriteAccessIsNotAnError() throws Exception {
        FakeGh gh = new FakeGh();
        setup(gh).createRepo("acme/team-ai-config", "결제팀", "민재", "minjae55");
        gh.canWrite = false;
        assertFalse(setup(gh).addMember("acme/team-ai-config", "지수", "jisu", false));
    }

    @Test
    void inviteAddsCollaboratorAndValidatesId() {
        FakeGh gh = new FakeGh();
        setup(gh).invite("acme/team-ai-config", "@jisu");
        assertTrue(gh.calls.contains("api -X PUT repos/acme/team-ai-config/collaborators/jisu -f permission=push"));
        assertThrows(IllegalArgumentException.class, () -> setup(gh).invite("acme/team-ai-config", "a b"));
    }

    @Test
    void fullNameAcceptsCommonRepoAddresses() {
        assertEquals("acme/team", TeamSetup.fullName("https://github.com/acme/team"));
        assertEquals("acme/team", TeamSetup.fullName("https://github.com/acme/team.git"));
        assertEquals("acme/team", TeamSetup.fullName("acme/team"));
        assertNull(TeamSetup.fullName("not a url"));
        // 브라우저 주소창에서 복사한 모양
        assertEquals("acme/team", TeamSetup.fullName("https://github.com/acme/team/tree/main/src"));
        assertEquals("acme/team", TeamSetup.fullName("github.com/acme/team?tab=readme"));
        assertEquals("acme/team", TeamSetup.fullName("git@github.com:acme/team.git"));
        assertNull(TeamSetup.fullName("https://gitlab.com/acme/team"));
    }

    @Test
    void checkRepoConfirmsPastedLinkBeforeTeamCreation() throws Exception {
        FakeGh gh = new FakeGh();
        TeamSetup ts = setup(gh);
        gh.repos.put("acme/shop", "{\"full_name\":\"acme/shop\",\"private\":true,\"permissions\":{\"push\":true}}");
        Map<String, Object> ok = ts.checkRepo("https://github.com/acme/shop/tree/main", "project", "minjae55");
        assertEquals(true, ok.get("ok"));
        assertEquals("https://github.com/acme/shop", ok.get("url"));
        assertEquals(false, ts.checkRepo("acme/nope", "project", "minjae55").get("ok"), "없는 저장소");
        assertEquals(false, ts.checkRepo("아무 글자", "project", "minjae55").get("ok"), "주소가 아님");

        assertEquals(false, ts.checkRepo("acme/shop", "team", "minjae55").get("ok"), "team.json 이 없으면 팀 설정 저장소가 아니다");
        gh.files.put("acme/shop/contents/team.json", "{\"name\":\"결제팀\"}");
        assertEquals(true, ts.checkRepo("acme/shop", "team", "minjae55").get("ok"));

        assertEquals(false, ts.checkRepo("shop", "new", "acme").get("ok"), "이미 있는 이름은 새로 못 만든다");
        Map<String, Object> fresh = ts.checkRepo("team-ai-config", "new", "minjae55");
        assertEquals(true, fresh.get("ok"));
        assertEquals("minjae55/team-ai-config", fresh.get("repo"));
    }

    @Test
    void retryAfterHalfMadeRepoResumesWithoutCreatingTwice() throws Exception {
        FakeGh gh = new FakeGh();
        // 지난번에 저장소만 만들고 team.json 을 올리다 멈춘 상태
        gh.repos.put("minjae55/team-ai-config", "{\"full_name\":\"minjae55/team-ai-config\",\"description\":\"" + TeamSetup.DESCRIPTION + "\",\"permissions\":{\"admin\":true,\"push\":true}}");
        gh.files.put("minjae55/team-ai-config/contents/skills/README.md", "이미 올라감");
        TeamSetup ts = setup(gh);
        assertEquals(true, ts.checkRepo("team-ai-config", "new", "minjae55").get("ok"), "만들다 멈춘 내 저장소는 이어서 만들 수 있다");
        ts.createRepo("team-ai-config", "결제팀", "민재", "minjae55");
        assertFalse(gh.calls.stream().anyMatch(c -> c.startsWith("repo create")), "저장소를 두 번 만들지 않는다");
        assertTrue(gh.files.containsKey("minjae55/team-ai-config/contents/team.json"));
        assertEquals("이미 올라감", gh.files.get("minjae55/team-ai-config/contents/skills/README.md"), "이미 있는 파일은 덮지 않는다");

        gh.repos.put("minjae55/blog", "{\"full_name\":\"minjae55/blog\",\"description\":\"내 블로그\",\"permissions\":{\"admin\":true}}");
        assertEquals(false, ts.checkRepo("blog", "new", "minjae55").get("ok"));
        assertThrows(IllegalArgumentException.class, () -> ts.createRepo("blog", "결제팀", "민재", "minjae55"), "키트가 만든 게 아닌 저장소엔 파일을 올리지 않는다");
        assertFalse(gh.files.containsKey("minjae55/blog/contents/team.json"));
    }

    @Test
    void onlyTeamLeaderPassesServerSideCheck() throws Exception {
        FakeGh gh = new FakeGh();
        TeamSetup ts = setup(gh);
        ts.createRepo("acme/team-ai-config", "결제팀", "민재", "minjae55");
        ts.addMember("acme/team-ai-config", "지수", "jisu", false);
        ts.requireAdmin("acme/team-ai-config", "minjae55");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ts.requireAdmin("acme/team-ai-config", "jisu"));
        assertEquals("팀장만 할 수 있어요", e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> ts.requireAdmin("acme/team-ai-config", null));
    }

    @Test
    void joinCheckPreviewsTeamOrExplainsWhyNot() throws Exception {
        FakeGh gh = new FakeGh();
        TeamSetup ts = setup(gh);
        gh.repos.put("acme/cfg", "{\"full_name\":\"acme/cfg\",\"private\":true,\"permissions\":{\"push\":false}}");
        gh.files.put("acme/cfg/contents/team.json", "{\"name\":\"결제팀\",\"members\":[{\"name\":\"민재\"}],\"projects\":[{\"name\":\"shop\",\"url\":\"https://github.com/acme/shop\"}]}");
        gh.files.put("acme/cfg/contents/context/AGENTS.md", "- 규칙");
        gh.raw.put("repos/acme/cfg/contents/skills", "[{\"name\":\"pay-debug\",\"type\":\"dir\"},{\"name\":\"README.md\",\"type\":\"file\"}]");
        Map<String, Object> ok = ts.checkRepo("https://github.com/acme/cfg", "join", "jisu");
        assertEquals(true, ok.get("ok"), "팀원은 읽기 권한만 있어도 참여할 수 있다");
        @SuppressWarnings("unchecked")
        Map<String, Object> team = (Map<String, Object>) ok.get("team");
        assertEquals("결제팀", team.get("name"));
        assertEquals(Arrays.asList("shop"), team.get("projects"));
        assertEquals(Arrays.asList("pay-debug"), team.get("skills"));
        assertEquals(true, team.get("rules"));
        assertEquals(false, ts.checkRepo("acme/cfg", "team", "jisu").get("ok"), "팀장으로 연결하려면 쓰기 권한이 필요하다");

        Map<String, Object> invited = ts.checkRepo("acme/team-ai-config", "join", "jisu");
        assertEquals(false, invited.get("ok"));
        assertEquals(true, invited.get("invited"));
        assertTrue(String.valueOf(invited.get("message")).contains("초대를 수락"));
        assertTrue(String.valueOf(ts.checkRepo("acme/none", "join", "jisu").get("message")).contains("팀장에게 초대를 요청"));
    }

    @Test
    void projectLinkIsStoredInOneShapeHoweverPasted() throws Exception {
        FakeGh gh = new FakeGh();
        TeamSetup ts = setup(gh);
        ts.createRepo("acme/team-ai-config", "결제팀", "민재", "minjae55");
        ts.addProject("acme/team-ai-config", "https://github.com/acme/shop/tree/main");
        ts.addProject("acme/team-ai-config", "git@github.com:acme/shop.git");
        JsonNode p = WorkspaceStore.JSON.readTree(gh.files.get("acme/team-ai-config/contents/team.json")).path("projects");
        assertEquals(1, p.size(), "같은 저장소는 한 번만");
        assertEquals("shop", p.get(0).path("name").asText(), "tree/main 을 이름으로 읽지 않는다");
        assertEquals("https://github.com/acme/shop", p.get(0).path("url").asText());
    }

    @Test
    void linkedProjectFolderShowsInProjectList() throws Exception {
        KitEnv env = new KitEnv(tmp.resolve("home"), "unused");
        Path proj = Files.createDirectories(tmp.resolve("shop"));
        new UiData(env).linkProject(proj.toString());
        new UiData(env).linkProject(proj.toString());
        List<Map<String, Object>> list = new Projects(env, false).list(new ArrayList<SessionLog.Session>(), 30);
        assertEquals(1, list.size());
        assertEquals("shop", list.get(0).get("name"));
    }
    private KitEnv envWithTeams(String primary, String... extra) throws Exception {
        KitEnv env = new KitEnv(tmp.resolve("h"), "unused");
        kit.core.LockFile lock = new kit.core.LockFile();
        lock.teamRepo = primary;
        lock.extraTeams.addAll(Arrays.asList(extra));
        lock.write(env.lockFile());
        return env;
    }

    @Test
    void connectedReposListsEveryTeamAndGuardsOtherRepos() throws Exception {
        KitEnv env = envWithTeams("https://github.com/acme/team-ai-config.git", "https://github.com/fit/fitlog-team.git");
        TeamSetup ts = new TeamSetup(env, new FakeGh());
        assertEquals(Arrays.asList("acme/team-ai-config", "fit/fitlog-team"), ts.connectedRepos());
        assertEquals("fit/fitlog-team", ts.requireConnected("fit/fitlog-team"));
        assertThrows(IllegalArgumentException.class, () -> ts.requireConnected("evil/other"), "연결 안 한 저장소에는 초대·기록하지 않는다");
    }

    @Test
    void searchUsersOnlyForValidIds() throws Exception {
        FakeGh gh = new FakeGh();
        assertEquals("jisu", setup(gh).searchUsers("jis").get(0).get("login"));
        assertTrue(setup(gh).searchUsers("a b&x").isEmpty());
        assertEquals(1, gh.calls.size(), "이상한 검색어는 GitHub을 부르지 않는다");
    }

    @Test
    void pendingInvitesAndCancel() throws Exception {
        FakeGh gh = new FakeGh();
        List<Map<String, Object>> p = setup(gh).pendingInvites("acme/team-ai-config");
        assertEquals("hyun", p.get(0).get("login"));
        setup(gh).cancelInvite("acme/team-ai-config", 31);
        assertTrue(gh.calls.contains("api -X DELETE repos/acme/team-ai-config/invitations/31"));
    }

    @Test
    void projectInviteUsesFolderOriginAndOnlyRepoAdmin() throws Exception {
        Path proj = Files.createDirectories(tmp.resolve("shop"));
        assertThrows(IllegalArgumentException.class, () -> TeamSetup.projectRepo(proj.toString()), "git 저장소가 아니면 초대할 곳이 없음");
        new ProcessBuilder("git", "init", "--quiet").directory(proj.toFile()).start().waitFor();
        new ProcessBuilder("git", "remote", "add", "origin", "git@gitlab.com:acme/shop.git").directory(proj.toFile()).start().waitFor();
        assertThrows(IllegalArgumentException.class, () -> TeamSetup.projectRepo(proj.toString()), "GitHub 저장소만");
        new ProcessBuilder("git", "remote", "set-url", "origin", "git@github.com:acme/shop.git").directory(proj.toFile()).start().waitFor();
        assertEquals("acme/shop", TeamSetup.projectRepo(proj.toString()));

        FakeGh gh = new FakeGh();
        gh.repos.put("acme/shop", "{\"permissions\":{\"admin\":true}}");
        assertTrue(setup(gh).projectAdmin("acme/shop"));
        setup(gh).inviteToProject("acme/shop", "@kim");
        assertTrue(gh.calls.contains("api -X PUT repos/acme/shop/collaborators/kim -f permission=push"));
        assertThrows(IllegalArgumentException.class, () -> setup(gh).projectAdmin("acme/none"), "볼 수 없는 저장소");

        FakeGh member = new FakeGh();
        member.repos.put("acme/shop", "{\"permissions\":{\"admin\":false,\"push\":true}}");
        assertFalse(setup(member).projectAdmin("acme/shop"));
        assertThrows(IllegalArgumentException.class, () -> setup(member).inviteToProject("acme/shop", "kim"));
        assertFalse(member.calls.stream().anyMatch(c -> c.contains("-X PUT")), "관리자가 아니면 GitHub에 초대를 보내지 않음");
    }

    @Test
    void projectInfoReadsOriginFromFolder() throws Exception {
        Path proj = Files.createDirectories(tmp.resolve("stylehub-web"));
        Map<String, Object> plain = TeamSetup.projectInfo(proj.toString());
        assertEquals("stylehub-web", plain.get("name"));
        assertEquals("", plain.get("url"), "git 저장소가 아니면 주소 없음");
        new ProcessBuilder("git", "init", "--quiet").directory(proj.toFile()).start().waitFor();
        new ProcessBuilder("git", "remote", "add", "origin", "https://github.com/acme/stylehub-web.git").directory(proj.toFile()).start().waitFor();
        assertEquals("https://github.com/acme/stylehub-web.git", TeamSetup.projectInfo(proj.toString()).get("url"));
        assertThrows(IllegalArgumentException.class, () -> TeamSetup.projectInfo(tmp.resolve("none").toString()));
    }
}
