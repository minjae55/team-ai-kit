package kit.command;

import kit.core.Git;
import kit.core.IssueSender;
import kit.core.KitEnv;
import kit.core.Team;
import kit.ui.Profile;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * 팀 보기·만들기·가입. 저장소 하나 = 팀 하나이고, 팀 정보는 그 저장소의 kit/team.json 에 있다.
 * 팀원은 보기와 가입 요청(join)만 하고, 관리자는 자기 저장소 복제본에서 init·add·remove 로 파일을 고친 뒤 커밋·푸시한다.
 */
@Command(name = "team", description = "내 팀(관리자·팀원)을 보고, 팀 가입을 요청한다. 관리자는 팀을 만들고 팀원을 추가한다",
        subcommands = {TeamCommand.Init.class, TeamCommand.Add.class, TeamCommand.Remove.class, TeamCommand.Join.class, TeamCommand.Source.class})
public class TeamCommand extends Common implements Callable<Integer> {

    @picocli.CommandLine.ParentCommand
    kit.KitCommand parent;

    @Override
    KitEnv env() {
        kit.KitCommand r = parent != null ? parent : new kit.KitCommand();
        return KitEnv.resolve(r.home, r.repo);
    }

    @Override
    public Integer call() {
        KitEnv env = env();
        if (!Git.isRepo(env.repoDir())) {
            stdout.println("키트가 설치돼 있지 않습니다. 먼저 설치하세요 (README의 \"설치\")");
            return 1;
        }
        String web = Git.githubWebUrl(Git.originUrl(env.repoDir()));
        String where = web != null ? web : String.valueOf(Git.originUrl(env.repoDir()));
        Team team = Team.read(env);
        try {
            kit.core.LockFile lock = kit.core.LockFile.readOrNull(env.lockFile());
            if (lock != null && lock.teamRepo != null) {
                stdout.println("팀 저장소(팀 스킬·팀 원칙): " + lock.teamRepo + " → 자세히: kit team source");
            }
        } catch (java.io.IOException ignored) {
            // 설치 기록을 못 읽어도 팀 정보는 보여 준다
        }
        if (team == null) {
            stdout.println("개인으로 쓰는 중이에요 (팀 없음)");
            stdout.println("  키트 저장소: " + where);
            stdout.println("  팀에 들어가려면: 팀 관리자에게 팀 키트 저장소 주소를 받아 그 주소로 다시 설치하세요");
            stdout.println("  팀을 만들려면: 이 저장소를 내 계정으로 포크(fork)한 뒤 그 복제본에서 kit team init");
            return 0;
        }
        String me = myName(env);
        stdout.println("팀: " + (team.name.isEmpty() ? "(이름 없음)" : team.name));
        stdout.println("  키트 저장소: " + where);
        List<String> admins = new ArrayList<String>();
        for (Team.Member m : team.admins()) {
            admins.add(label(m, me));
        }
        stdout.println("  관리자: " + (admins.isEmpty() ? "(없음)" : String.join(", ", admins)));
        List<String> all = new ArrayList<String>();
        for (Team.Member m : team.members) {
            all.add(label(m, me) + (m.admin ? " (관리자)" : ""));
        }
        stdout.println("  팀원 " + team.members.size() + "명: " + String.join(", ", all));
        if (me == null) {
            stdout.println("  내 닉네임이 없어 목록에서 나를 찾지 못했어요. 가입을 요청하려면: kit team join --name <닉네임>");
        } else if (team.find(me) == null) {
            stdout.println("  나(" + me + ")는 아직 팀원 목록에 없어요. 가입을 요청하려면: kit team join");
        }
        return 0;
    }

    @Command(name = "source", description = "팀 저장소(팀 스킬·팀 원칙)를 두 번째 출처로 연결한다. 키트 프로그램·공용 스킬은 원래 키트 저장소에서 계속 받는다. 주소 없이 실행하면 지금 연결을 보여 준다")
    static class Source extends Common implements Callable<Integer> {

        @picocli.CommandLine.ParentCommand
        TeamCommand team;

        @Parameters(index = "0", arity = "0..1", paramLabel = "<주소>", description = "팀 저장소 git 주소 (skills/<이름>/SKILL.md, context/AGENTS.md)")
        String url;

        @Option(names = "--off", description = "팀 저장소 연결을 끊고 팀 스킬을 내 AI 도구에서 뺀다 (함께 연결한 팀은 주소와 같이: kit team source <주소> --off)")
        boolean off;

        @Option(names = "--add", description = "지금 팀은 두고 다른 팀 저장소를 함께 연결한다 (여러 팀에 속할 때). 두 팀의 스킬·원칙이 모두 설치된다")
        boolean add;

        @Override
        KitEnv env() {
            return team.env();
        }

        @Override
        public Integer call() throws Exception {
            KitEnv env = env();
            kit.core.LockFile lock = kit.core.LockFile.readOrNull(env.lockFile());
            if (lock == null) {
                error("설치 기록이 없습니다. 먼저 키트를 설치하세요");
                return 1;
            }
            if (url == null && !off) {
                if (lock.teamRepo == null) {
                    stdout.println("팀 저장소: 연결 안 됨 (공용 키트만 씀)");
                    stdout.println("  연결: kit team source <팀 저장소 주소>");
                } else {
                    stdout.println("팀 저장소: " + lock.teamRepo + " (" + lock.teamCommit + ")");
                    List<String> skills = kit.core.Installer.skillNames(env.teamSkillsSource());
                    stdout.println("  팀 스킬 " + skills.size() + "개" + (skills.isEmpty() ? "" : ": " + String.join(", ", skills)));
                    stdout.println("  팀 원칙: " + (env.hasTeamContext() ? env.teamContextSource() : "없음"));
                    for (String extra : lock.extraTeams) {
                        stdout.println("  함께 연결한 팀 저장소: " + extra + " (" + lock.extraTeamCommits.getOrDefault(extra, "아직 안 받음") + ")");
                    }
                    for (String name : kit.core.TeamSource.overrides(env)) {
                        stdout.println("  " + name + ": 팀 스킬이 같은 이름의 공용 스킬을 대신합니다");
                    }
                }
                return 0;
            }
            if (add || (off && url != null && lock.extraTeams.contains(url.trim()))) {
                return extra(env, lock, url == null ? "" : url.trim());
            }
            String next = off ? null : url.trim();
            if (next != null && next.equals(lock.teamRepo)) {
                stdout.println("이미 연결된 팀 저장소입니다: " + next + " (업데이트는 kit sync)");
                return 0;
            }
            // 주소가 바뀌면 받아 둔 팀 저장소를 새로 받는다 (~/.kit 안의 키트 폴더만 지운다)
            kit.core.Installer.deleteTree(env.teamRepoDir());
            lock.teamRepo = next;
            lock.teamCommit = null;
            lock.write(env.lockFile());
            stdout.println(off ? "팀 저장소 연결을 끊었습니다" : "팀 저장소를 연결합니다: " + next);
            kit.core.SyncService.Options o = new kit.core.SyncService.Options();
            o.version = lock.pinned;
            return new kit.core.SyncService(env, out(), stdout).run(o);
        }

        /** 다른 팀을 함께 연결(--add)하거나, 함께 연결한 팀 하나를 끊는다(<주소> --off). 처음 연결한 팀은 그대로 둔다 */
        private int extra(KitEnv env, kit.core.LockFile lock, String u) throws Exception {
            if (u == null || u.isEmpty()) {
                error("팀 저장소 주소를 알려 주세요");
                return 1;
            }
            if (add && lock.teamRepo == null) {   // 아직 팀이 없으면 첫 팀으로 연결한다
                lock.teamRepo = u;
                lock.teamCommit = null;
                stdout.println("팀 저장소를 연결합니다: " + u);
            } else if (add) {
                if (u.equals(lock.teamRepo) || lock.extraTeams.contains(u)) {
                    stdout.println("이미 연결된 팀 저장소입니다: " + u + " (업데이트는 kit sync)");
                    return 0;
                }
                lock.extraTeams.add(u);
                stdout.println("팀 저장소를 함께 연결합니다: " + u);
            } else {
                lock.extraTeams.remove(u);
                lock.extraTeamCommits.remove(u);
                kit.core.Installer.deleteTree(env.extraTeamDir(u));   // ~/.kit/teams 안의 받아 둔 폴더만 지운다
                stdout.println("팀 저장소 연결을 끊었습니다: " + u);
            }
            lock.write(env.lockFile());
            kit.core.SyncService.Options o = new kit.core.SyncService.Options();
            o.version = lock.pinned;
            return new kit.core.SyncService(env, out(), stdout).run(o);
        }
    }

    static String label(Team.Member m, String me) {
        return m.name + (m.github.isEmpty() ? "" : " @" + m.github) + (me != null && m.name.equalsIgnoreCase(me) ? " [나]" : "");
    }

    static String myName(KitEnv env) {
        Profile p = Profile.read(env);
        return p == null || p.name.trim().isEmpty() ? null : p.name.trim();
    }

    /** 관리자 명령이 고칠 저장소 복제본. 받아 둔 키트(~/.kit/repo)는 팀원용이라 고치지 않는다 */
    abstract static class AdminCommand extends Common implements Callable<Integer> {

        @picocli.CommandLine.ParentCommand
        TeamCommand team;

        @Option(names = "--dir", description = "팀 키트 저장소 복제본 폴더 (기본: 지금 폴더)")
        Path dir;

        @Override
        KitEnv env() {
            return team.env();
        }

        Path repoDir() {
            Path d = (dir != null ? dir : Paths.get("")).toAbsolutePath().normalize();
            if (!Files.isDirectory(d.resolve("kit/skills"))) {
                error("키트 저장소 폴더가 아닙니다 (kit/skills 가 없음): " + d);
                stdout.println("  팀 키트 저장소를 내 PC에 clone 한 폴더에서 실행하거나 --dir 로 알려 주세요");
                return null;
            }
            if (d.equals(env().repoDir().toAbsolutePath().normalize())) {
                error("~/.kit/repo 는 키트가 받아 쓰는 폴더라 고치지 않습니다. 팀 저장소를 따로 clone 한 폴더에서 실행하세요");
                return null;
            }
            return d;
        }

        void pushHint(Path repo) {
            stdout.println("  다음: " + repo + " 에서 커밋하고 기본 브랜치에 올리세요. 팀원은 다음 업데이트 때 바뀐 목록을 봐요");
            stdout.println("    git add " + Team.PATH + " && git commit -m \"chore: 팀원 목록 갱신\" && git push");
        }
    }

    @Command(name = "init", description = "(관리자) 팀 키트 저장소에 팀 정보 파일(kit/team.json)을 만든다. 나는 관리자로 들어간다")
    public static class Init extends AdminCommand {

        @Option(names = "--name", required = true, description = "팀 이름 (예: 결제팀)")
        String teamName;

        @Option(names = "--admin", description = "관리자 닉네임 (기본: 내 프로필 이름)")
        String admin;

        @Option(names = "--github", description = "관리자 GitHub 아이디 (선택)")
        String github;

        @Option(names = "--force", description = "이미 있는 팀 정보를 지우고 새로 만든다 (포크해 온 다른 팀 목록을 비울 때)")
        boolean force;

        @Override
        public Integer call() throws Exception {
            Path repo = repoDir();
            if (repo == null) {
                return 1;
            }
            Path file = repo.resolve(Team.PATH);
            Team old = Team.readFile(file);
            if (old != null && !force) {
                stdout.println("이미 팀 정보가 있습니다: " + (old.name.isEmpty() ? "(이름 없음)" : old.name) + ", 팀원 " + old.members.size() + "명");
                stdout.println("  다른 팀 저장소를 포크해 와서 목록을 비우려면 --force 를 붙이세요");
                return 1;
            }
            String a = admin != null ? admin : myName(env());
            if (a == null) {
                error("관리자 닉네임을 --admin 으로 알려 주세요");
                return 1;
            }
            Team t = new Team();
            try {
                t.name = Team.cleanName(teamName);
                t.members.add(new Team.Member(Team.cleanName(a), Team.cleanGithub(github), true));
            } catch (IllegalArgumentException e) {
                error(e.getMessage());
                return 1;
            }
            t.write(file);
            stdout.println("팀을 만들었습니다: " + t.name + " (관리자 " + t.members.get(0).name + ")");
            stdout.println("  파일: " + file);
            pushHint(repo);
            return 0;
        }
    }

    @Command(name = "add", description = "(관리자) 팀원을 추가한다. 가입 요청 이슈를 받으면 실행하고 커밋·푸시한다")
    public static class Add extends AdminCommand {

        @Parameters(index = "0", description = "팀원 닉네임")
        String member;

        @Option(names = "--github", description = "GitHub 아이디 (선택)")
        String github;

        @Option(names = "--admin", description = "관리자로 추가")
        boolean asAdmin;

        @Override
        public Integer call() throws Exception {
            Path repo = repoDir();
            if (repo == null) {
                return 1;
            }
            Path file = repo.resolve(Team.PATH);
            Team t = Team.readFile(file);
            if (t == null) {
                error("팀 정보가 없습니다. 먼저 kit team init --name <팀 이름>");
                return 1;
            }
            Team.Member m;
            try {
                m = new Team.Member(Team.cleanName(member), Team.cleanGithub(github), asAdmin);
            } catch (IllegalArgumentException e) {
                error(e.getMessage());
                return 1;
            }
            Team.Member old = t.find(m.name);
            if (old != null) {
                t.members.set(t.members.indexOf(old), new Team.Member(old.name,
                        m.github.isEmpty() ? old.github : m.github, old.admin || asAdmin));
                stdout.println("이미 팀원입니다: " + old.name + (asAdmin && !old.admin ? " → 관리자로 바꿨습니다" : ""));
            } else {
                t.members.add(m);
                stdout.println("팀원을 추가했습니다: " + m.name + (m.admin ? " (관리자)" : "") + " · 지금 " + t.members.size() + "명");
            }
            t.write(file);
            pushHint(repo);
            return 0;
        }
    }

    @Command(name = "remove", description = "(관리자) 팀원을 뺀다")
    public static class Remove extends AdminCommand {

        @Parameters(index = "0", description = "팀원 닉네임")
        String member;

        @Override
        public Integer call() throws Exception {
            Path repo = repoDir();
            if (repo == null) {
                return 1;
            }
            Path file = repo.resolve(Team.PATH);
            Team t = Team.readFile(file);
            Team.Member m = t == null ? null : t.find(member);
            if (m == null) {
                error("팀원 목록에 없습니다: " + member);
                return 1;
            }
            if (m.admin && t.admins().size() == 1) {
                error("마지막 관리자는 뺄 수 없습니다. 다른 사람을 먼저 관리자로 추가하세요 (kit team add <닉네임> --admin)");
                return 1;
            }
            t.members.remove(m);
            t.write(file);
            stdout.println("팀원을 뺐습니다: " + m.name + " · 지금 " + t.members.size() + "명");
            pushHint(repo);
            return 0;
        }
    }

    @Command(name = "join", description = "팀 관리자에게 가입을 요청한다 (팀 키트 저장소에 이슈. gh 로그인돼 있으면 바로, 아니면 링크). 사람이 응이라고 한 뒤에만 실행")
    public static class Join extends Common implements Callable<Integer> {

        @picocli.CommandLine.ParentCommand
        TeamCommand team;

        @Option(names = "--name", description = "팀에서 쓸 닉네임 (기본: 내 프로필 이름)")
        String nick;

        @Option(names = "--github", description = "내 GitHub 아이디 (선택. 관리자가 저장소 권한을 줄 때 씀)")
        String github;

        @Override
        KitEnv env() {
            return team.env();
        }

        @Override
        public Integer call() throws Exception {
            KitEnv env = env();
            Team t = Team.read(env);
            if (t == null) {
                stdout.println("지금 키트는 개인용이라 들어갈 팀이 없어요 (팀 정보 파일 없음)");
                stdout.println("  팀 관리자에게 팀 키트 저장소 주소를 받아 그 주소로 다시 설치하세요");
                return 1;
            }
            String n;
            String g;
            try {
                n = Team.cleanName(nick != null ? nick : myName(env));
                g = Team.cleanGithub(github);
            } catch (IllegalArgumentException | NullPointerException e) {
                error("닉네임을 --name 으로 알려 주세요");
                return 1;
            }
            if (t.find(n) != null) {
                stdout.println("이미 " + t.name + " 팀원입니다: " + n);
                return 0;
            }
            String title = "[팀 가입] " + n;
            String body = "### 닉네임\n\n" + n
                    + "\n\n### GitHub 아이디\n\n" + (g.isEmpty() ? "_No response_" : g)
                    + "\n\n---\n관리자: 팀 저장소 복제본에서 `kit team add \"" + n + "\"" + (g.isEmpty() ? "" : " --github " + g)
                    + "` 를 실행하고 커밋·푸시하면 가입이 끝나요.\n\n_kit team join 으로 요청_\n";
            String web = Git.githubWebUrl(Git.originUrl(env.repoDir()));
            String link = web == null ? null : web + "/issues/new?template=team-join.yml"
                    + "&title=" + URLEncoder.encode(title, "UTF-8")
                    + "&nickname=" + URLEncoder.encode(n, "UTF-8")
                    + (g.isEmpty() ? "" : "&github=" + URLEncoder.encode(g, "UTF-8"));
            IssueSender.Result r = IssueSender.send(env, title, body, "team-join", link);
            if (r.created) {
                stdout.println(t.name + " 관리자에게 가입을 요청했습니다: " + r.url);
                stdout.println("  관리자가 받아 주면 다음 업데이트(kit sync) 때 팀원 목록에 내가 보여요");
                return 0;
            }
            if (r.url != null) {
                if (!r.message.isEmpty()) {
                    stdout.println(r.message);
                }
                stdout.println("gh 로그인이 안 돼 있어 바로 올리지 못했습니다. 이 링크를 열어 제출 버튼을 누르세요:");
                stdout.println("  " + r.url);
                return 0;
            }
            stdout.println(r.message);
            return 1;
        }
    }
}
