package kit.command;

import kit.core.TeamBranch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.Callable;

/** 팀 스크럼 보기: 팀원들이 올린 그 날의 "한 일 · 오늘 할 일 · 남은 일" (kit-team 브랜치의 scrum/<날짜>/) */
@Command(name = "scrum", description = "팀 스크럼 보기: 팀원들이 올린 한 일·오늘 할 일·막힌 것을 날짜별로 모아 본다")
public class ScrumCommand extends Common implements Callable<Integer> {

    @Option(names = "--day", description = "날짜 yyyy-MM-dd (기본: 오늘, 없으면 가장 최근 날)")
    String day;

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    @Override
    public Integer call() throws Exception {
        Path dir = ReviewCommand.repoRoot(Paths.get(project != null ? project : ".").toAbsolutePath().normalize());
        if (dir == null) {
            stdout.println("git 저장소가 아니에요");
            return 1;
        }
        TeamBranch t = new TeamBranch(dir);
        if (!t.fetch()) {
            stdout.println("아직 올라온 스크럼이 없어요 (" + TeamBranch.BRANCH + " 브랜치 없음). 팀원 각자 kit share on 후 하루 마무리 메모를 올리면 모여요");
            return 0;
        }
        String want = day != null ? day : new SimpleDateFormat("yyyy-MM-dd").format(new Date());
        TreeSet<String> days = new TreeSet<String>();
        for (String p : t.list("scrum/")) {
            String[] parts = p.split("/");
            if (parts.length == 3 && parts[1].compareTo(want) <= 0) {
                days.add(parts[1]);
            }
        }
        if (days.isEmpty()) {
            stdout.println(want + " 까지 올라온 스크럼이 없어요");
            return 0;
        }
        String shown = days.contains(want) ? want : days.last();
        List<String> files = t.list("scrum/" + shown + "/");
        stdout.println("# 팀 스크럼 " + shown + (shown.equals(want) ? "" : " (" + want + " 것은 아직 없어서 가장 최근 날)") + " · " + files.size() + "명\n");
        for (String p : files) {
            String body = t.read(p);
            if (body != null) {
                stdout.println(body.trim());
                stdout.println();
            }
        }
        return 0;
    }
}
