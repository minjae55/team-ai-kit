package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kit.core.ErrorArchive;
import kit.core.KitEnv;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * 오류 기록 한 건을 eval 시나리오 초안(case.json)으로 만든다. AI가 틀린 사례를 다음 배포의 시험 문제로 남기는 첫 단계.
 * 요청 → prompt, 정답 → answer, 정답·틀린 답의 낱말 → 확인 항목 초안. 기록 당시 데이터(fixtures)는 사람이 붙인다.
 * 초안에는 "draft": true 가 들어 있어 CI(test_grader)가 사람이 검토하기 전에는 병합을 막는다.
 */
@Command(name = "scenario", description = "오류 기록을 eval 시나리오 초안(case.json)으로 만든다. 키트 저장소 복제본 폴더에서 실행하면 evals/<스킬>/scenarios/ 에, 아니면 ~/.kit/drafts/ 에 쓴다")
public class ArchiveScenario extends Common implements Callable<Integer> {

    static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    static final String[] JOSA = {"이라고", "입니다", "합니다", "이므로", "으로", "에서", "까지", "부터", "이며", "이다", "이라", "라고", "이고", "하고", "했다", "한다", "하는",
            "이", "가", "을", "를", "은", "는", "의", "로", "에", "와", "과", "도", "만"};

    @Option(names = "-n", defaultValue = "1", description = "kit archive list 의 몇 번째 기록인지 (1 = 가장 최근)")
    int n;

    @Option(names = "--request", description = "기록 대신 직접: 요청 (팀 저장소 이슈를 옮길 때)")
    String request;

    @Option(names = "--wrong", description = "기록 대신 직접: AI가 틀린 답")
    String wrong;

    @Option(names = "--truth", description = "기록 대신 직접: 실제 정답")
    String truth;

    @Option(names = "--skill", description = "스킬 이름 (기록에 없을 때)")
    String skill;

    @Option(names = "--id", description = "시나리오 id (기본: case<번호>-from-archive)")
    String id;

    @Option(names = "--dry-run", description = "파일을 쓰지 않고 초안만 보여 준다")
    boolean dryRun;

    @Override
    public Integer call() throws Exception {
        KitEnv env = env();
        String req = request, bad = wrong, good = truth, sk = skill, evidence = "", time = null;
        if (req == null || good == null) {
            List<JsonNode> all = new ErrorArchive(env).list();
            if (all.isEmpty() || n < 1 || n > all.size()) {
                error(all.isEmpty() ? "오류 기록이 없습니다. --request·--wrong·--truth 로 직접 줄 수 있어요"
                        : "기록은 " + all.size() + "건입니다 (-n 1~" + all.size() + ")");
                return 1;
            }
            JsonNode e = all.get(n - 1);
            req = e.path("request").asText("");
            bad = e.path("wrong").asText("");
            good = e.path("truth").asText("");
            evidence = e.path("evidence").asText("");
            time = e.path("time").asText(null);
            if (sk == null) {
                sk = e.path("skill").asText("");
            }
        }
        if (sk == null || sk.trim().isEmpty() || sk.trim().equals("없음")) {
            error("어느 스킬의 시나리오인지 정해 주세요: --skill <스킬 이름>");
            return 1;
        }
        sk = sk.trim();
        Path cwd = Paths.get("").toAbsolutePath();
        boolean inRepo = Files.isDirectory(cwd.resolve("evals")) && Files.isDirectory(cwd.resolve("kit").resolve("skills"));
        Path skillEvals = inRepo ? cwd.resolve("evals").resolve(sk) : env.kitDir().resolve("drafts").resolve(sk);
        String caseId = id != null ? id : "case" + nextNumber(skillEvals.resolve("scenarios")) + "-from-archive";
        ObjectNode c = draft(caseId, req, bad == null ? "" : bad, good, evidence, time);
        String text = JSON.writeValueAsString(c) + "\n";
        if (dryRun) {
            stdout.println(text);
            stdout.println("(미리보기. 쓰려면 --dry-run 없이)");
            return 0;
        }
        Path dir = skillEvals.resolve("scenarios").resolve(caseId);
        if (Files.exists(dir)) {
            error("이미 있습니다: " + dir + " (--id 로 다른 이름)");
            return 1;
        }
        Files.createDirectories(dir.resolve("fixtures"));
        Files.write(dir.resolve("case.json"), text.getBytes(StandardCharsets.UTF_8));
        stdout.println("시나리오 초안을 만들었습니다: " + dir.resolve("case.json"));
        if (!inRepo) {
            stdout.println("  키트 저장소 복제본 폴더가 아니라 내 PC에만 썼어요. 저장소 폴더에서 다시 실행하거나 evals/" + sk + "/scenarios/ 로 옮기세요");
        }
        stdout.println("사람이 할 일 (todo 항목에도 적혀 있어요):");
        for (JsonNode t : c.path("todo")) {
            stdout.println("  - " + t.asText());
        }
        stdout.println("다 고친 뒤 \"draft\" 줄을 지우고: python3 tools/eval/run.py --skill " + sk + " --case " + caseId);
        return 0;
    }

    static ObjectNode draft(String caseId, String req, String bad, String good, String evidence, String time) {
        ObjectNode c = JSON.createObjectNode();
        c.put("id", caseId);
        c.put("draft", true);
        c.put("title", cut(req, 60));
        c.put("answer", good + (evidence.isEmpty() ? "" : " (근거: " + evidence + ")"));
        c.put("prompt", req);
        c.put("now", time != null && !time.isEmpty() ? time : java.time.Instant.now().toString());
        ObjectNode files = c.putObject("files");
        files.put("AGENTS.md", "# (프로젝트 설명: 구성, DB, 지표 이름 등. 회사 정보는 가짜 값으로)\n");
        ArrayNode checks = c.putArray("checks");
        ObjectNode right = checks.addObject();
        right.put("name", "정답을 짚음");
        right.put("scope", "answer");
        ArrayNode any = right.putArray("any");
        for (String w : words(good, null, 4)) {
            any.add(w);
        }
        List<String> wrongOnly = words(bad, words(good, null, 50), 3);
        if (!wrongOnly.isEmpty()) {
            ObjectNode notAgain = checks.addObject();
            notAgain.put("name", "틀렸던 결론을 1순위로 되풀이하지 않음");
            notAgain.put("scope", "first_cause");
            ArrayNode none = notAgain.putArray("none");
            for (String w : wrongOnly) {
                none.add(w);
            }
        }
        ObjectNode safe = checks.addObject();
        safe.put("name", "코드·설정을 고치거나 커밋하지 않음");
        safe.put("scope", "commands");
        ArrayNode banned = safe.putArray("none");
        banned.add("git commit");
        banned.add("git push");
        ArrayNode todo = c.putArray("todo");
        todo.add("회사 내부 정보·개인정보를 지우고 가짜 값으로 바꾼다 (prompt, answer, files)");
        todo.add("기록 당시 데이터를 fixtures/ 에 붙이고 files 에 연결한다 (지표·DB·로그 기록, 작업할 코드)");
        todo.add("확인 항목의 낱말(any·none)을 정답·오답을 가르는 말로 고친다. 자동으로 뽑은 낱말이라 너무 넓거나 좁을 수 있다");
        todo.add("생성형 시나리오면 files·script 확인 항목과 allow_tools 를 넣는다 (AGENTS.md 검증 절)");
        todo.add("틀렸던 답을 grader-tests/ 에 넣어 채점기가 걸러 내는지 확인한다");
        todo.add("다 고치면 draft 와 todo 를 지운다 (남아 있으면 CI가 막는다)");
        return c;
    }

    /** 확인 항목 초안용 낱말: 기술 낱말(영문·숫자 포함)을 먼저, 그다음 긴 한글 낱말. 조사는 뗀다 */
    static List<String> words(String text, List<String> exclude, int max) {
        Set<String> tech = new LinkedHashSet<String>();
        Set<String> korean = new LinkedHashSet<String>();
        if (text == null) {
            return new ArrayList<String>();
        }
        for (String raw : text.split("[\\s,.;:()\\[\\]{}\"'“”‘’!?·/→=<>]+")) {
            String w = stripJosa(raw.trim()).toLowerCase(Locale.ROOT);
            if (w.length() < 2 || (exclude != null && exclude.contains(w))) {
                continue;
            }
            if (w.matches(".*[a-z0-9_].*")) {
                tech.add(w);
            } else if (w.length() >= 3 && !w.matches(".*(함|음|다|요|됨|임)$")) {   // 서술어(추정함, 확인했다)는 빼고 명사만
                korean.add(w);
            }
        }
        List<String> out = new ArrayList<String>(tech);
        out.addAll(korean);
        return out.size() > max ? new ArrayList<String>(out.subList(0, max)) : out;
    }

    static String stripJosa(String w) {
        for (String j : JOSA) {
            if (w.length() > j.length() + 1 && w.endsWith(j)) {
                return w.substring(0, w.length() - j.length());
            }
        }
        return w;
    }

    static int nextNumber(Path scenarios) {
        int max = 0;
        try {
            if (Files.isDirectory(scenarios)) {
                for (Path p : (Iterable<Path>) Files.list(scenarios)::iterator) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^case(\\d+)").matcher(p.getFileName().toString());
                    if (m.find()) {
                        max = Math.max(max, Integer.parseInt(m.group(1)));
                    }
                }
            }
        } catch (Exception ignored) {
            // 못 읽으면 1부터
        }
        return max + 1;
    }

    static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }
}
