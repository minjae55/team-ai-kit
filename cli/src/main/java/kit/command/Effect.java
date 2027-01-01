package kit.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kit.core.Installer;
import kit.core.KitEnv;
import kit.ui.SessionLog;
import kit.ui.UiData;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 키트 효과 추정 (이 PC의 Claude Code 대화 기록, 숫자만. 요청 원문은 내보내지 않는다).
 * 1. 적용: 팀 스킬이 맞는 요청(kit/insights/patterns.json 의 낱말)이었던 대화 중 실제로 스킬을 쓴 비율, 놓친 스킬
 * 2. 효과: 팀 스킬을 쓴 대화와 안 쓴 대화의 교정 비율("아니", "다시" 등으로 시작하는 내 메시지)과 대화 길이
 * 작업 종류가 달라 정확한 실험은 아니다. 방향을 보는 용도이고, 확인하려면 같은 요청을 스킬 있이·없이 돌려 본다.
 */
final class Effect {

    static final int MIN_SESSIONS = 5;
    static final Pattern CORRECTION = Pattern.compile("^\\s*(아니|그게 아니|그거 말고|다시 해|다시해|틀렸|잘못|왜 그렇게|그렇게 말고)"
            + "|(^|\\s)아니(\\s|야|요|$)|뭐\\s?하고 있는|갑자기 .{0,30}왜|그건 왜 하|그걸 왜 하|하지 말라");
    private static final ObjectMapper JSON = new ObjectMapper();

    static final class Result {
        int sessions;            // 본 대화 수 (임시 폴더·한 마디 대화 제외)
        int matched;             // 팀 스킬이 맞는 요청이었던 대화
        int applied;             // 그중 스킬을 쓴 대화
        Map<String, Integer> missed = new LinkedHashMap<String, Integer>();   // 스킬 → 놓친 대화 수
        int withN, withPrompts, withCorrections;
        int withoutN, withoutPrompts, withoutCorrections;
        /** 스킬 → {쓴 대화 수, 그중 사람이 바로잡은("아니", "다시 해" 등) 대화 수}. 평가를 묻지 않고 행동으로 본다 */
        Map<String, int[]> bySkill = new LinkedHashMap<String, int[]>();
        int correctedSessions;
    }

    /** 스킬 결과에 대한 반응으로 보는 요청 수 */
    static final int AFTER = 3;

    private Effect() {}

    static boolean correctedAfter(SessionLog.Session s, String skill) {
        Integer at = s.skillAt.get(skill);
        if (at == null) {
            for (Map.Entry<String, Integer> e : s.skillAt.entrySet()) {
                if (e.getKey().endsWith(":" + skill)) {
                    at = e.getValue();
                }
            }
        }
        int from = at == null ? 0 : at;
        for (int i = from; i < Math.min(s.promptTexts.size(), from + AFTER); i++) {
            if (CORRECTION.matcher(s.promptTexts.get(i)).find()) {
                return true;
            }
        }
        return false;
    }

    static Result measure(KitEnv env, int days) throws IOException {
        List<String> team = new Installer(env, null, true).repoSkills();
        List<JsonNode> patterns = new ArrayList<JsonNode>();
        for (JsonNode p : patterns(env).path("patterns")) {
            if ("skill".equals(p.path("kind").asText())) {
                patterns.add(p);
            }
        }
        Result r = new Result();
        for (SessionLog.Session s : SessionLog.recent(env.home().resolve(".claude").resolve("projects"), days, env.sessionCache())) {
            if (CandidatesCommand.noise(s)) {
                continue;
            }
            r.sessions++;
            List<String> used = new ArrayList<String>();
            for (String k : s.skills) {
                String n = k.substring(k.lastIndexOf(':') + 1);
                if (team.contains(n)) {
                    used.add(n);
                }
            }
            int corrections = 0;
            for (String t : s.promptTexts) {
                if (CORRECTION.matcher(t).find()) {
                    corrections++;
                }
            }
            if (used.isEmpty()) {
                r.withoutN++;
                r.withoutPrompts += s.prompts;
                r.withoutCorrections += corrections;
            } else {
                r.withN++;
                r.withPrompts += s.prompts;
                r.withCorrections += corrections;
                // 스킬 탓으로 세는 교정은 그 스킬을 쓴 직후 요청 몇 개 안에서만 (긴 대화의 다른 일 교정은 빼고)
                boolean anyCorrected = false;
                for (String n : new java.util.LinkedHashSet<String>(used)) {
                    int[] c = r.bySkill.computeIfAbsent(n, k -> new int[2]);
                    c[0]++;
                    if (correctedAfter(s, n)) {
                        c[1]++;
                        anyCorrected = true;
                    }
                }
                if (anyCorrected) {
                    r.correctedSessions++;
                }
            }
            // 대화 앞부분(제목·처음 세 요청)에 스킬 낱말이 있으면 "스킬이 맞는 요청"으로 본다
            StringBuilder head = new StringBuilder(s.title).append('\n').append(s.firstPrompt);
            for (int i = 0; i < Math.min(3, s.promptTexts.size()); i++) {
                head.append('\n').append(s.promptTexts.get(i));
            }
            String text = head.toString().toLowerCase(Locale.ROOT);
            String want = null;
            boolean hit = false;
            for (JsonNode p : patterns) {
                List<String> covered = new ArrayList<String>();
                for (JsonNode c : p.path("coveredBy")) {
                    if (team.contains(c.asText())) {
                        covered.add(c.asText());
                    }
                }
                if (covered.isEmpty() || !matches(text, p.path("keywords"))) {
                    continue;
                }
                if (want == null) {
                    want = covered.get(0);
                }
                for (String c : covered) {
                    hit |= used.contains(c);
                }
            }
            if (want != null) {
                r.matched++;
                if (hit || !used.isEmpty()) {
                    r.applied++;
                } else {
                    r.missed.merge(want, 1, Integer::sum);
                }
            }
        }
        return r;
    }

    /** 한 줄 요약. 대화가 너무 적으면 그렇다고 말한다 */
    static String line(KitEnv env, int days) throws IOException {
        Result r = measure(env, days);
        StringBuilder b = new StringBuilder("[팀 AI 키트] 지난 " + days + "일 효과 (Claude Code 대화 " + r.sessions + "개, 추정): ");
        if (r.sessions < MIN_SESSIONS) {
            return b.append("아직 대화가 적어 말하기 일러요").toString();
        }
        if (r.matched == 0) {
            b.append("팀 스킬이 맞는 요청이 없었어요");
        } else {
            b.append("스킬이 맞는 대화 ").append(r.matched).append("개 중 ").append(r.applied).append("개에서 사용");
            if (!r.missed.isEmpty()) {
                List<Map.Entry<String, Integer>> m = new ArrayList<Map.Entry<String, Integer>>(r.missed.entrySet());
                m.sort((x, y) -> y.getValue() - x.getValue());
                List<String> parts = new ArrayList<String>();
                int total = 0;
                for (Map.Entry<String, Integer> e : m) {
                    total += e.getValue();
                    if (parts.size() < 3) {
                        parts.add(UiData.skillName(env, e.getKey()) + " " + e.getValue());
                    }
                }
                b.append(" (놓침 ").append(total).append(": ").append(String.join(", ", parts)).append(m.size() > 3 ? " 외" : "").append(')');
            }
        }
        if (r.withN > 0 && r.withoutN > 0) {
            b.append(" · 교정 비율 스킬 씀 ").append(pct(r.withCorrections, r.withPrompts))
                    .append(" vs 안 씀 ").append(pct(r.withoutCorrections, r.withoutPrompts))
                    .append(" · 대화 길이 ").append(avg(r.withPrompts, r.withN)).append(" vs ").append(avg(r.withoutPrompts, r.withoutN));
        } else if (r.withN == 0) {
            b.append(" · 팀 스킬을 쓴 대화가 없어 비교할 수 없어요");
        }
        String corrected = corrected(env, r);
        if (corrected != null) {
            b.append(" · ").append(corrected);
        }
        return b.toString();
    }

    /** "스킬 쓴 대화 12개 중 바로잡은 대화 1개 (쿼리 분석 1)". 스킬 쓴 대화가 없으면 null */
    static String corrected(KitEnv env, Result r) {
        if (r.withN == 0) {
            return null;
        }
        StringBuilder b = new StringBuilder("스킬 쓴 대화 " + r.withN + "개 중 바로잡은 대화 " + r.correctedSessions + "개");
        List<Map.Entry<String, int[]>> m = new ArrayList<Map.Entry<String, int[]>>();
        for (Map.Entry<String, int[]> e : r.bySkill.entrySet()) {
            if (e.getValue()[1] > 0) {
                m.add(e);
            }
        }
        m.sort((x, y) -> y.getValue()[1] - x.getValue()[1]);
        List<String> parts = new ArrayList<String>();
        for (int i = 0; i < Math.min(3, m.size()); i++) {
            parts.add(UiData.skillName(env, m.get(i).getKey()) + " " + m.get(i).getValue()[1] + "/" + m.get(i).getValue()[0]);
        }
        if (!parts.isEmpty()) {
            b.append(" (").append(String.join(", ", parts)).append(m.size() > 3 ? " 외" : "").append(')');
        }
        return b.toString();
    }

    static String pct(int a, int b) {
        return b == 0 ? "-" : Math.round(100.0 * a / b) + "%";
    }

    static String avg(int total, int n) {
        return n == 0 ? "-" : String.valueOf(Math.round((double) total / n));
    }

    private static boolean matches(String text, JsonNode keywords) {
        for (JsonNode k : keywords) {
            if (text.contains(k.asText().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode patterns(KitEnv env) throws IOException {
        Path f = env.repoDir().resolve("kit").resolve("insights").resolve("patterns.json");
        if (Files.exists(f)) {
            return JSON.readTree(f.toFile());
        }
        try (InputStream in = Effect.class.getResourceAsStream("/insights/patterns.json")) {
            return in == null ? JSON.createObjectNode() : JSON.readTree(in);
        }
    }
}
