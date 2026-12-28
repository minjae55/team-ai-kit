package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.ErrorArchive;
import kit.core.KitEnv;
import kit.ui.UiServer;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.Callable;

@Command(name = "archive", description = "오류 아카이브: AI가 틀렸던 것과 실제 정답을 내 PC에 남기고, 팀 이슈 양식 링크를 만든다",
        subcommands = {ArchiveCommand.Add.class, ArchiveCommand.Send.class, ArchiveCommand.ListAll.class, ArchiveScenario.class})
public class ArchiveCommand implements Runnable {

    @picocli.CommandLine.ParentCommand
    kit.KitCommand parent;

    @Override
    public void run() {
        new picocli.CommandLine(this).usage(System.out);
    }

    @Command(name = "add", description = "한 건 남긴다 (대화 중 에이전트가 초안을 쓰고 사람이 확인한 뒤 실행)")
    public static class Add extends Common implements Callable<Integer> {

        @Option(names = "--request", required = true, description = "무엇을 요청했나")
        String request;

        @Option(names = "--wrong", required = true, description = "AI가 뭐라고 했나 (틀린 결론이나 잘못한 행동)")
        String wrong;

        @Option(names = "--truth", required = true, description = "실제 정답·원인")
        String truth;

        @Option(names = "--skill", description = "쓴 팀 스킬 이름 (없으면 비움)")
        String skill;

        @Option(names = "--evidence", description = "정답을 확인한 근거 (지표·쿼리 결과·로그·커밋)")
        String evidence;

        @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
        String project;

        @Option(names = "--session", description = "대화(세션) id")
        String session;

        @Override
        public Integer call() throws Exception {
            KitEnv env = env();
            String dir = project != null ? project : Paths.get("").toAbsolutePath().toString();
            String name = Paths.get(dir).getFileName() == null ? dir : Paths.get(dir).getFileName().toString();
            ObjectNode e;
            try {
                e = new ErrorArchive(env).add(skill, name, request, wrong, truth, evidence, "agent", session);
            } catch (IllegalArgumentException ex) {
                error(ex.getMessage());
                return 1;
            }
            stdout.println("오류 아카이브에 남겼습니다 (" + new ErrorArchive(env).file() + ")");
            stdout.println("  스킬: " + (e.path("skill").asText().isEmpty() ? "(없음)" : e.path("skill").asText()) + " · 프로젝트: " + name);
            String issue = UiServer.shareIssueUrl(env, skill, truth, request, wrong, evidence);
            if (issue != null) {
                stdout.println("키트 저장소에 오류를 제출하려면: kit archive send (사람이 \"응\"이라고 답한 뒤에만)");
                stdout.println("직접 제출하려면 이 링크에서 내용을 확인하고 제출하세요 (회사 내부 정보·개인정보는 지우고):");
                stdout.println("  " + issue);
            } else {
                stdout.println("키트 저장소가 GitHub가 아니라 이슈 링크는 만들지 않았습니다");
            }
            return 0;
        }
    }

    @Command(name = "send", description = "남긴 오류를 키트 저장소 이슈로 제출한다 (gh 로그인돼 있으면 바로, 아니면 링크). 사람이 응이라고 한 뒤에만 실행")
    public static class Send extends Common implements Callable<Integer> {

        @Option(names = "--all", description = "제출 안 한 것 모두 (기본: 가장 최근 1건)")
        boolean all;

        @Override
        public Integer call() throws Exception {
            KitEnv env = env();
            ErrorArchive archive = new ErrorArchive(env);
            List<JsonNode> unsent = archive.unsent();
            if (unsent.isEmpty()) {
                stdout.println("제출할 오류가 없습니다");
                return 0;
            }
            List<JsonNode> targets = all ? unsent : unsent.subList(0, 1);
            for (JsonNode e : targets) {
                String skill = skillOrEmpty(e.path("skill").asText(""));
                String version = "";
                kit.core.LockFile lock = kit.core.LockFile.readOrNull(env.lockFile());
                if (lock != null && lock.version != null) {
                    version = lock.version;
                }
                String body = "### 스킬\n\n" + (skill.isEmpty() ? "(없음)" : skill)
                        + "\n\n### 키트 버전\n\n" + version
                        + "\n\n### 무엇을 요청했나요\n\n" + e.path("request").asText("")
                        + "\n\n### AI가 뭐라고 했나요\n\n" + e.path("wrong").asText("")
                        + "\n\n### 실제 정답·원인은 무엇이었나요\n\n" + e.path("truth").asText("")
                        + (e.path("evidence").asText("").isEmpty() ? "" : "\n\n근거: " + e.path("evidence").asText())
                        + "\n\n_kit archive send 로 제출_\n";
                String link = UiServer.shareIssueUrl(env, skill, e.path("truth").asText(""), e.path("request").asText(""),
                        e.path("wrong").asText(""), e.path("evidence").asText(""));
                kit.core.IssueSender.Result r = kit.core.IssueSender.send(env,
                        issueTitle(skill, e.path("request").asText("")), body, "ai-wrong", link);
                if (r.created) {
                    archive.markSent(e.path("time").asText(), r.url);
                    stdout.println("오류를 제출했습니다: " + r.url);
                } else if (r.url != null) {
                    archive.markSent(e.path("time").asText(), "link");
                    if (!r.message.isEmpty()) {
                        stdout.println(r.message);
                    }
                    stdout.println("gh 로그인이 안 돼 있어 바로 올리지 못했습니다. 이 링크를 열어 제출 버튼을 누르세요:");
                    stdout.println("  " + r.url);
                } else {
                    stdout.println(r.message);
                    return 1;
                }
            }
            int left = archive.unsent().size();
            if (left > 0) {
                stdout.println("아직 제출 안 한 오류 " + left + "개 (모두: kit archive send --all)");
            }
            return 0;
        }

        private static String cut(String s, int max) {
            return s.length() > max ? s.substring(0, max) + "…" : s;
        }
    }

    @Command(name = "list", description = "남긴 기록을 최근 순으로 보여 준다")
    public static class ListAll extends Common implements Callable<Integer> {

        @Option(names = "-n", defaultValue = "20", description = "보여 줄 개수")
        int n;

        @Override
        public Integer call() throws Exception {
            List<JsonNode> all = new ErrorArchive(env()).list();
            if (all.isEmpty()) {
                stdout.println("남긴 기록이 없습니다");
                return 0;
            }
            for (JsonNode e : all.subList(0, Math.min(n, all.size()))) {
                stdout.println("- " + e.path("time").asText().replace('T', ' ').replaceAll("\\..*", "")
                        + " · " + (e.path("skill").asText().isEmpty() ? "스킬 없음" : e.path("skill").asText())
                        + " · " + e.path("project").asText());
                stdout.println("  요청: " + e.path("request").asText());
                stdout.println("  AI: " + e.path("wrong").asText());
                stdout.println("  실제: " + e.path("truth").asText());
            }
            stdout.println("총 " + all.size() + "건");
            return 0;
        }
    }

    /** AI가 스킬 칸에 "없음"을 적은 기록은 스킬 없음으로 본다 (제목이 "[오류 아카이브] 없음"이 되지 않게) */
    public static String skillOrEmpty(String skill) {
        String t = skill == null ? "" : skill.trim();
        return t.matches("\\(?없음\\)?|-|none") ? "" : t;
    }

    /** 이슈 제목: 스킬 이름만으로는 무슨 일인지 몰라서 요청을 함께 붙인다 */
    public static String issueTitle(String skill, String request) {
        return "[오류 아카이브] " + (skill.isEmpty() ? "" : skill + ": ") + (request.length() > 40 ? request.substring(0, 40) + "…" : request);
    }
}
