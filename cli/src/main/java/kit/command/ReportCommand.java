package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.KitEnv;
import kit.core.TeamBranch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 팀 효과 리포트. 팀원마다 이 PC의 기록으로 주간 숫자를 만들고(kit share on 한 사람만 kit-team 에 올림), 팀 전체를 표로 본다.
 * 올리는 것은 숫자뿐이다: 자동 리뷰 횟수·지적 수, 충돌 경고 수, 팀 규칙이 된 교정 수, 팀 스킬 사용 수, 트러블슈팅 기록 수, 하루 마무리 메모 수.
 */
@Command(name = "report", description = "팀 효과 리포트: 팀원들의 주간 숫자(자동 리뷰·충돌 경고·팀 규칙·스킬 사용·트러블슈팅 기록)를 표로 본다")
public class ReportCommand extends Common implements Callable<Integer> {

    static final String[] COLUMNS = {"reviews", "review_issues", "conflicts", "rules", "skills", "troubleshoot", "notes"};
    static final String[] TITLES = {"자동 리뷰", "리뷰 지적", "충돌 경고", "팀 규칙", "스킬 사용", "트러블슈팅", "마무리 메모"};
    static final Pattern REVIEW_DONE = Pattern.compile("^(\\d{2})-(\\d{2}) \\S+ (\\S+) \\S+ 리뷰 끝: 문제 (\\d+|\\?)건");
    private static final ObjectMapper JSON = new ObjectMapper();

    @Option(names = "--share", description = "이 프로젝트의 이번 주 내 숫자를 kit-team 브랜치에 올린다 (kit share on 이 필요)")
    boolean share;

    @Option(names = "--dry-run", description = "--share 와 함께: 올릴 내용만 보여 주고 올리지 않는다")
    boolean dryRun;

    @Option(names = "--weeks", description = "몇 주를 볼지 (기본 2: 이번 주와 지난주)")
    int weeks = 2;

    @Option(names = "--project", description = "프로젝트 폴더 (기본: 지금 폴더)")
    String project;

    @Option(names = "--auto", hidden = true, description = "SessionStart 훅: 공유를 켰으면 하루 한 번 올리고, 일주일에 한 번 지난주 팀 요약을 한 줄")
    boolean auto;

    /** 시험용: 오늘 날짜 (yyyy-MM-dd) */
    @Option(names = "--today", hidden = true)
    String today;

    @Override
    public Integer call() throws Exception {
        if (auto && System.getenv("KIT_EVAL_FIXTURES") != null) {
            return 0;
        }
        KitEnv env = env();
        Path dir = ReviewCommand.repoRoot(Paths.get(project != null ? project : ".").toAbsolutePath().normalize());
        if (dir == null) {
            if (!auto) {
                stdout.println("git 저장소가 아니에요");
            }
            return auto ? 0 : 1;
        }
        LocalDate day = today != null ? LocalDate.parse(today) : LocalDate.now();
        if (auto) {
            return auto(env, dir, day);
        }
        if (share) {
            ObjectNode mine = stats(env, dir, day);
            String path = "stats/" + week(day) + "/" + TeamBranch.safe(ShareCommand.member(env, dir)) + ".json";
            String body = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(mine) + "\n";
            if (dryRun) {
                stdout.println("올릴 내용 (" + TeamBranch.BRANCH + ":" + path + "):");
                stdout.print(body);
                return 0;
            }
            if (!ShareCommand.on(env, dir, "stats")) {
                stdout.println("이 프로젝트는 숫자 공유가 꺼져 있어요. 먼저 kit share on (올라갈 내용 미리보기: kit report --share --dry-run)");
                return 1;
            }
            new TeamBranch(dir).put(Collections.singletonMap(path, body), ShareCommand.member(env, dir) + ": " + week(day) + " 숫자");
            stdout.println("올렸어요: " + TeamBranch.BRANCH + ":" + path);
            return 0;
        }
        TeamBranch t = new TeamBranch(dir);
        boolean fetched = t.fetch();
        for (int w = 0; w < Math.max(1, weeks); w++) {
            LocalDate d = day.minusWeeks(w);
            Map<String, JsonNode> rows = rows(t, week(d));
            if (!rows.containsKey(ShareCommand.member(env, dir)) && w == 0) {
                rows.put(ShareCommand.member(env, dir) + " (나, 안 올림)", stats(env, dir, d));
            }
            stdout.println(table(week(d) + (w == 0 ? " (이번 주)" : ""), rows));
        }
        if (!fetched) {
            stdout.println("아직 팀원이 올린 숫자가 없어요 (" + TeamBranch.BRANCH + " 브랜치 없음). 팀원 각자 kit share on 하면 하루 한 번 자동으로 올라가요");
        } else if (!ShareCommand.on(env, dir, "stats")) {
            stdout.println("내 숫자는 아직 안 올렸어요. 올리려면 kit share on");
        }
        return 0;
    }

    int auto(KitEnv env, Path dir, LocalDate day) {
        try {
            if (!ShareCommand.on(env, dir, "stats")) {
                return 0;
            }
            Path mark = env.kitDir().resolve("share").resolve(TeamBranch.safe(dir.getFileName().toString()) + ".stats");
            if (!Files.exists(mark) || !new String(Files.readAllBytes(mark), StandardCharsets.UTF_8).trim().equals(day.toString())) {
                ObjectNode mine = stats(env, dir, day);
                String path = "stats/" + week(day) + "/" + TeamBranch.safe(ShareCommand.member(env, dir)) + ".json";
                new TeamBranch(dir).put(Collections.singletonMap(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(mine) + "\n"),
                        ShareCommand.member(env, dir) + ": " + week(day) + " 숫자");
                Files.createDirectories(mark.getParent());
                Files.write(mark, day.toString().getBytes(StandardCharsets.UTF_8));
            }
            // 일주일에 한 번: 지난주 팀 요약 한 줄
            Path weekly = env.kitDir().resolve("share").resolve(TeamBranch.safe(dir.getFileName().toString()) + ".weekly");
            String last = week(day.minusWeeks(1));
            if (Files.exists(weekly) && new String(Files.readAllBytes(weekly), StandardCharsets.UTF_8).trim().equals(last)) {
                return 0;
            }
            Map<String, JsonNode> rows = rows(new TeamBranch(dir), last);
            if (!rows.isEmpty()) {
                stdout.println("[팀 AI 키트] 지난주(" + last + ") 팀 " + rows.size() + "명: " + sumLine(rows) + " · 표: kit report");
            }
            Files.write(weekly, last.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            // 네트워크·권한 문제는 세션을 막지 않는다
        }
        return 0;
    }

    static String week(LocalDate d) {
        return String.format("%d-W%02d", d.get(IsoFields.WEEK_BASED_YEAR), d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    /** kit-team 에 올라온 그 주의 팀원별 숫자 (이름 → 숫자) */
    static Map<String, JsonNode> rows(TeamBranch t, String week) throws IOException {
        Map<String, JsonNode> out = new LinkedHashMap<String, JsonNode>();
        for (String p : t.list("stats/" + week + "/")) {
            String body = t.read(p);
            if (body == null) {
                continue;
            }
            try {
                JsonNode n = JSON.readTree(body);
                String name = n.path("member").asText(p.substring(p.lastIndexOf('/') + 1).replaceAll("\\.json$", ""));
                out.put(name, n);
            } catch (IOException | RuntimeException bad) {
                // 깨진 파일은 건너뜀
            }
        }
        return out;
    }

    static String table(String title, Map<String, JsonNode> rows) {
        StringBuilder b = new StringBuilder("## " + title + "\n\n| 팀원 |");
        for (String t : TITLES) {
            b.append(' ').append(t).append(" |");
        }
        b.append("\n|---|");
        for (int i = 0; i < TITLES.length; i++) {
            b.append("---:|");
        }
        b.append('\n');
        long[] sum = new long[COLUMNS.length];
        for (Map.Entry<String, JsonNode> e : rows.entrySet()) {
            b.append("| ").append(e.getKey()).append(" |");
            for (int i = 0; i < COLUMNS.length; i++) {
                long v = e.getValue().path(COLUMNS[i]).asLong();
                sum[i] += v;
                b.append(' ').append(v).append(" |");
            }
            b.append('\n');
        }
        if (rows.size() > 1) {
            b.append("| **합계** |");
            for (long v : sum) {
                b.append(" **").append(v).append("** |");
            }
            b.append('\n');
        }
        if (rows.isEmpty()) {
            b.append("| (올라온 숫자 없음) |");
            for (int i = 0; i < COLUMNS.length; i++) {
                b.append(" |");
            }
            b.append('\n');
        }
        return b.toString();
    }

    static String sumLine(Map<String, JsonNode> rows) {
        long[] sum = new long[COLUMNS.length];
        for (JsonNode n : rows.values()) {
            for (int i = 0; i < COLUMNS.length; i++) {
                sum[i] += n.path(COLUMNS[i]).asLong();
            }
        }
        return "자동 리뷰 " + sum[0] + "번(지적 " + sum[1] + "건), 충돌 경고 " + sum[2] + "번, 새 팀 규칙 " + sum[3] + "개, 팀 스킬 " + sum[4] + "번, 트러블슈팅 기록 " + sum[5] + "개";
    }

    /** 이 PC 기록으로 이 프로젝트의 그 주 내 숫자 */
    static ObjectNode stats(KitEnv env, Path dir, LocalDate day) throws IOException {
        LocalDate from = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate to = from.plusDays(6);
        String name = dir.getFileName().toString();
        ObjectNode n = JSON.createObjectNode();
        n.put("member", ShareCommand.member(env, dir));
        n.put("week", week(day));
        n.put("updated", day.toString());

        int reviews = 0, issues = 0;
        for (String l : lines(env.kitDir().resolve("reviews").resolve("review.log"))) {
            Matcher m = REVIEW_DONE.matcher(l);
            if (m.find() && m.group(3).equals(name)) {
                LocalDate d = dateOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), day);
                if (!d.isBefore(from) && !d.isAfter(to)) {
                    reviews++;
                    issues += m.group(4).equals("?") ? 0 : Integer.parseInt(m.group(4));
                }
            }
        }
        n.put("reviews", reviews);
        n.put("review_issues", issues);
        n.put("conflicts", countTsv(env.kitDir().resolve("conflicts.log"), name, from, to));
        n.put("rules", countTsv(env.kitDir().resolve("rules.log"), name, from, to));

        int skills = 0;
        ObjectNode by = JSON.createObjectNode();
        String root = ShareCommand.real(dir).toLowerCase();
        for (String l : lines(env.kitDir().resolve("usage.jsonl"))) {
            try {
                JsonNode u = JSON.readTree(l);
                String raw = u.path("project").asText("");
                String p = raw.isEmpty() ? "" : ShareCommand.real(Paths.get(raw)).toLowerCase();
                if (p.isEmpty() || !(p.equals(root) || p.startsWith(root + "/"))) {
                    continue;
                }
                LocalDate d = Instant.parse(u.path("time").asText()).atZone(ZoneId.systemDefault()).toLocalDate();
                if (!d.isBefore(from) && !d.isAfter(to)) {
                    skills++;
                    String s = u.path("skill").asText("?");
                    by.put(s, by.path(s).asInt() + 1);
                }
            } catch (IOException | RuntimeException bad) {
                // 깨진 줄은 건너뜀
            }
        }
        n.put("skills", skills);
        n.set("skills_by", by);

        String email = ReviewCommand.git(dir, "config", "user.email");
        int ts = 0;
        if (!email.isEmpty()) {
            String added = ReviewCommand.git(dir, "log", "--all", "--diff-filter=A", "--name-only", "--format=", "--author=" + email,
                    "--since=" + from + " 00:00", "--until=" + to + " 23:59:59", "--", "docs/troubleshooting/");
            for (String l : added.split("\n")) {
                if (l.trim().endsWith(".md")) {
                    ts++;
                }
            }
        }
        n.put("troubleshoot", ts);

        int notes = 0;
        Path nd = env.kitDir().resolve("notes").resolve(name.replaceAll("[^\\w가-힣.-]+", "_"));
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (Files.isRegularFile(nd.resolve(d + ".md"))) {
                notes++;
            }
        }
        n.put("notes", notes);
        return n;
    }

    /** review.log 는 월-일만 적는다: 오늘보다 뒤면 작년 */
    static LocalDate dateOf(int month, int dayOfMonth, LocalDate today) {
        LocalDate d = LocalDate.of(today.getYear(), month, dayOfMonth);
        return d.isAfter(today) ? d.minusYears(1) : d;
    }

    /** "yyyy-MM-dd HH:mm<TAB>저장소<TAB>…" 줄 중 그 저장소·기간의 수 */
    static int countTsv(Path f, String name, LocalDate from, LocalDate to) throws IOException {
        int n = 0;
        for (String l : lines(f)) {
            String[] c = l.split("\t");
            if (c.length >= 2 && c[1].equals(name) && c[0].length() >= 10) {
                try {
                    LocalDate d = LocalDate.parse(c[0].substring(0, 10));
                    if (!d.isBefore(from) && !d.isAfter(to)) {
                        n++;
                    }
                } catch (RuntimeException bad) {
                    // 날짜가 깨진 줄
                }
            }
        }
        return n;
    }

    static List<String> lines(Path f) throws IOException {
        List<String> out = new ArrayList<String>();
        if (!Files.isRegularFile(f)) {
            return out;
        }
        try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            String l;
            while ((l = r.readLine()) != null) {
                out.add(l);
            }
        }
        return out;
    }
}
