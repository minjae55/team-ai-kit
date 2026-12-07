package kit.command;

import kit.core.Git;
import kit.core.IssueSender;
import kit.core.KitEnv;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.net.URLEncoder;
import java.util.concurrent.Callable;

/**
 * 스킬 제안을 키트 저장소 이슈로 올린다 (양식: skill-request). 대화에서 AI가 초안을 쓰고, 사람이 "응"이라고 한 뒤에만 실행한다.
 */
@Command(name = "propose", description = "반복하는 일을 팀 스킬로 만들자고 키트 저장소에 제안한다 (gh 로그인돼 있으면 바로, 아니면 링크)")
public class ProposeCommand extends Common implements Callable<Integer> {

    @Option(names = "--task", required = true, description = "어떤 일을 반복하나요")
    String task;

    @Option(names = "--how", description = "지금은 어떻게 하나요")
    String how;

    @Option(names = "--done", description = "잘했다는 기준은")
    String done;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        String h = how == null ? "" : how.trim();
        String d = done == null ? "" : done.trim();
        String body = "### 어떤 일을 반복하나요\n\n" + task.trim()
                + "\n\n### 지금은 어떻게 하나요\n\n" + (h.isEmpty() ? "_No response_" : h)
                + "\n\n### 잘했다는 기준은\n\n" + (d.isEmpty() ? "_No response_" : d)
                + "\n\n_kit propose 로 제출_\n";
        String title = "[스킬 제안] " + (task.length() > 50 ? task.substring(0, 50) + "…" : task.trim());
        String web = Git.githubWebUrl(Git.originUrl(env.repoDir()));
        String link = web == null ? null : web + "/issues/new?template=skill-request.yml"
                + "&title=" + URLEncoder.encode(title, "UTF-8")
                + "&task=" + URLEncoder.encode(task.trim(), "UTF-8")
                + (h.isEmpty() ? "" : "&how=" + URLEncoder.encode(h, "UTF-8"))
                + (d.isEmpty() ? "" : "&done=" + URLEncoder.encode(d, "UTF-8"));
        IssueSender.Result r = IssueSender.send(env, title, body, "skill-request", link);
        if (r.created) {
            stdout.println("스킬을 제안했습니다: " + r.url);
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
