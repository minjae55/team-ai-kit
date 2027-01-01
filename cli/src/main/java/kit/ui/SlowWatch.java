package kit.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import kit.command.WatchCommand;
import kit.core.AlertWatch;
import kit.core.DbDetect;
import kit.core.KitEnv;

/** 프로젝트마다 느린 쿼리 감시 상태: DB 종류, 돌고 있는지, 켜려면 무엇이 더 필요한지 (Overview 에 보인다) */
final class SlowWatch {
    private SlowWatch() {
    }

    /** DB를 쓰지 않는 프로젝트(설정도 없고 빌드 파일에 DB도 없음)는 null */
    static Map<String, Object> status(KitEnv env, Path dir) throws IOException {
        Map<String, String> e = AlertWatch.projectEnv(dir);
        String db = DbDetect.normalize(e.get("INCIDENT_DB_TYPE"));
        if (db == null) {
            db = DbDetect.detect(dir);
        }
        boolean prom = e.containsKey("PROM_URL");
        if (db == null && e.isEmpty()) {
            return null;
        }
        List<String> missing = new ArrayList<String>();
        if (db == null) {
            missing.add("type");
        }
        String cnf = e.get("INCIDENT_DB_CNF");
        if (cnf == null) {
            missing.add("cnf");
        } else if (!Files.isRegularFile(Paths.get(cnf.replaceFirst("^~", System.getProperty("user.home"))))) {
            missing.add("cnf-file");
        }
        if ("postgres".equals(db) && !e.containsKey("INCIDENT_DB_NAME")) {
            missing.add("name");
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("dir", dir.toString());
        m.put("db", db);
        m.put("container", e.containsKey("INCIDENT_DB_CONTAINER") ? e.get("INCIDENT_DB_CONTAINER") : DbDetect.container(dir));
        m.put("prom", prom);
        m.put("grafana", PromDetect.grafana(dir));
        m.put("missing", missing);
        m.put("running", WatchCommand.running(env, dir));
        m.put("off", Files.exists(env.kitDir().resolve("watch-off")));
        m.put("slowMs", WatchCommand.projectInt(dir, "WATCH_SLOW_MS", 200, 1, 600000));
        m.put("intervalSec", WatchCommand.projectInt(dir, "WATCH_INTERVAL", 15, 5, 3600));
        m.put("p95Ms", e.containsKey("WATCH_P95_MS") ? WatchCommand.projectInt(dir, "WATCH_P95_MS", 0, 1, 600000) : null);
        m.put("rangeMin", WatchCommand.projectInt(dir, "WATCH_RANGE_MIN", 30, 5, 1440));
        m.put("stepSec", WatchCommand.projectInt(dir, "WATCH_STEP_SEC", 60, 15, 3600));
        m.put("found", found(env.kitDir().resolve("watch").resolve(dir.getFileName().toString()).resolve("alerts.md"), 50));
        if (!missing.isEmpty()) {
            Map<String, String> c = DbCreds.find(dir);
            m.put("autoFrom", c == null ? null : c.get("source"));   // 버튼 하나로 켤 수 있는지 (값은 보내지 않음)
        }
        return m;
    }

    /** 최근 대화 프로젝트와 태스크 폴더(Overview 프로젝트와 같은 범위) */
    static List<Map<String, Object>> list(KitEnv env, List<Map<String, Object>> projects) {
        java.util.LinkedHashSet<String> dirs = new java.util.LinkedHashSet<String>();
        for (Map<String, Object> p : projects) {
            if (p.get("path") != null) {
                dirs.add(p.get("path").toString());
            }
        }
        WorkspaceStore store = new WorkspaceStore(env.kitDir().resolve("workspace"));
        Path general = env.kitDir().resolve("general");
        for (String id : store.ids()) {
            try {
                String wd = store.loadConfig(id).workingDirectory;
                if (wd != null && !wd.isEmpty() && !Paths.get(wd).equals(general)) {
                    dirs.add(Projects.mainRepo(wd));
                }
            } catch (IOException | RuntimeException ignored) {
                // 깨진 태스크는 건너뛴다
            }
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (String path : dirs) {
            try {
                Path d = Paths.get(path);
                if (d != null && Files.isDirectory(d)) {
                    Map<String, Object> s = status(env, d);
                    if (s != null) {
                        out.add(s);
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // 읽지 못한 프로젝트는 건너뛴다
            }
        }
        return out;
    }

    private static final java.util.regex.Pattern HEAD = java.util.regex.Pattern.compile("^\\[(\\d\\d:\\d\\d):\\d\\d] (⚠|ℹ) ?(.*)$");
    private static final java.util.regex.Pattern ROW = java.util.regex.Pattern.compile(
            "^\\s+\\d+\\. 평균 (\\S+)(?: \\(감시 전 평균 (\\S+)\\))? × (\\d+)회, 합계 ([^,\\s]+)(.*)$");

    /**
     * 감시(watch.py)가 잡은 느린 쿼리: ~/.kit/watch/<프로젝트>/alerts.md 의 알림 덩어리를 최근 것부터.
     * {time(yyyy-MM-ddTHH:mm), kind(slow·direct·other), avg, before, count, total, extra, sql, plan}
     */
    static List<Map<String, Object>> found(Path alerts, int limit) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (!Files.isRegularFile(alerts)) {
            return out;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(alerts, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            return out;
        }
        String day = "";
        String startHm = "";
        String time = null;
        String kind = "slow";
        Map<String, Object> cur = null;
        for (String line : lines) {
            java.util.regex.Matcher st = java.util.regex.Pattern.compile("^# 감시 기록 (\\d{4}-\\d\\d-\\d\\d) (\\d\\d:\\d\\d)").matcher(line);
            if (st.find()) {
                day = st.group(1);
                startHm = st.group(2);
                continue;
            }
            java.util.regex.Matcher h = HEAD.matcher(line);
            if (h.matches()) {
                String d = day;
                if (!d.isEmpty() && h.group(1).compareTo(startHm) < 0) {   // 자정을 넘긴 감시
                    d = java.time.LocalDate.parse(day).plusDays(1).toString();
                }
                time = d.isEmpty() ? h.group(1) : d + "T" + h.group(1);
                kind = "⚠".equals(h.group(2)) ? "slow" : h.group(3).startsWith("직접 조회") ? "direct" : "other";
                cur = null;
                continue;
            }
            java.util.regex.Matcher r = ROW.matcher(line);
            if (r.matches() && time != null) {
                cur = new LinkedHashMap<String, Object>();
                cur.put("time", time);
                cur.put("kind", kind);
                cur.put("avgMs", ms(r.group(1)));
                cur.put("beforeMs", r.group(2) == null ? null : ms(r.group(2)));
                cur.put("count", Integer.parseInt(r.group(3)));
                cur.put("totalMs", ms(r.group(4)));
                cur.put("extra", r.group(5).replaceFirst("^,\\s*", "").trim());
                out.add(cur);
                continue;
            }
            String t = line.trim();
            if (cur != null && !t.isEmpty() && !t.startsWith("```")) {
                if (t.startsWith("실행 계획:")) {
                    cur.put("plan", t.substring("실행 계획:".length()).trim());
                } else if (!cur.containsKey("sql")) {
                    cur.put("sql", t.length() > 2000 ? t.substring(0, 2000) : t);
                }
            }
        }
        java.util.Collections.reverse(out);
        return out.size() > limit ? new ArrayList<Map<String, Object>>(out.subList(0, limit)) : out;
    }

    /** watch.py 의 "340ms", "4.5ms", "1.20초" → ms 숫자 (화면은 ms 로 통일) */
    static Double ms(String v) {
        try {
            if (v.endsWith("초")) {
                return Math.round(Double.parseDouble(v.substring(0, v.length() - 1)) * 1000 * 10) / 10.0;
            }
            return Double.parseDouble(v.replace("ms", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
