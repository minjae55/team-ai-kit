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
        assertTrue(gh.calls.get(0).startsWith("repo create minjae55/team-ai-config --private"));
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
