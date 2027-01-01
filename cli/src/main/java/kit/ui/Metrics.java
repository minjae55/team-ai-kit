package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kit.core.KitEnv;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 시스템 현황: 프로젝트마다 지표 주소(AGENTS.md의 PROM_URL 또는 ~/.kit/ui.json)에서 최근 30분 값을 가져온다.
 * ui.json 예: {"projects":{"stylehub-b2b-perf":{"title":"stylehub 현황","metrics":[{"label":"협의 목록 p95","query":"...","unit":"ms","scale":1000}]}}}
 * 예전 방식(맨 위 "prometheus"·"metrics")도 그대로 읽는다.
 */
public final class Metrics {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final KitEnv env;

    public Metrics(KitEnv env) {
        this.env = env;
    }

    /** 설정 없이 PROM_URL만 있는 프로젝트에 보여 줄 Spring Boot(Micrometer) 기본 지표 */
    static final String DEFAULT_METRICS = "["
            + "{\"label\":\"응답 시간 p95\",\"query\":\"histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket[1m])))\",\"unit\":\"ms\",\"scale\":1000},"
            + "{\"label\":\"처리량\",\"query\":\"sum(rate(http_server_requests_seconds_count[1m]))\",\"unit\":\"req/s\",\"lowerIsBetter\":false},"
            + "{\"label\":\"5xx 비율\",\"query\":\"sum(rate(http_server_requests_seconds_count{status=~\\\"5..\\\"}[1m])) / clamp_min(sum(rate(http_server_requests_seconds_count[1m])), 1e-9) * 100\",\"unit\":\"%\"},"
            + "{\"label\":\"DB 커넥션 사용\",\"query\":\"sum(hikaricp_connections_active)\",\"unit\":\"개\"}]";

    /** 예전 방식(프로젝트 구분 없이 ~/.kit/ui.json 맨 위에 둔 설정)만 읽는다 */
    public Map<String, Object> read() throws IOException {
        return read(java.util.Collections.<Map<String, Object>>emptyList(), null);
    }

    /**
     * 프로젝트별 시스템 현황. 고른 프로젝트(selected = 폴더 경로)의 지표를 가져온다.
     * - 지표 주소: ui.json "projects"의 그 프로젝트 "prometheus" → 프로젝트 AGENTS.md의 PROM_URL
     * - 지표 목록: ui.json "projects"의 그 프로젝트 "metrics" → 기본 지표(Spring Boot)
     * - 고른 게 없으면 가장 최근에 작업한 프로젝트(projects는 최근 순). 그 프로젝트에 지표가 없으면 보여 주지 않는다
     *   (다른 프로젝트 현황이 내 프로젝트처럼 보이지 않게). ui.json 맨 위 설정(예전 방식)은 프로젝트 기록이 없을 때만
     */
    public Map<String, Object> read(List<Map<String, Object>> projects, String selected) throws IOException {
        Path cfgFile = env.kitDir().resolve("ui.json");
        JsonNode cfg = Files.exists(cfgFile) ? JSON.readTree(cfgFile.toFile()) : JSON.createObjectNode();
        boolean legacy = !cfg.path("prometheus").asText("").isEmpty() && cfg.path("metrics").size() > 0;

        List<Map<String, Object>> options = new ArrayList<Map<String, Object>>();
        if (legacy) {
            options.add(option(cfg.path("metricsTitle").asText("시스템 현황"), ""));
        }
        Map<String, Object> chosen = null;
        for (Map<String, Object> p : projects) {
            JsonNode pc = projectConfig(cfg, p);
            String prom = pc.path("prometheus").asText((String) p.get("prometheus"));
            if (prom == null || prom.isEmpty()) {
                continue;
            }
            options.add(option((String) p.get("name"), (String) p.get("path")));
            if (selected != null && selected.equals(p.get("path"))) {
                chosen = p;
            }
        }

        Map<String, Object> out;
        if (chosen != null) {
            JsonNode pc = projectConfig(cfg, chosen);
            String prom = pc.path("prometheus").asText((String) chosen.get("prometheus"));
            JsonNode metrics = pc.path("metrics").size() > 0 ? pc.path("metrics") : JSON.readTree(DEFAULT_METRICS);
            java.nio.file.Path cdir = java.nio.file.Paths.get((String) chosen.get("path"));
            rangeMin = kit.command.WatchCommand.projectInt(cdir, "WATCH_RANGE_MIN", 30, 5, 1440);
            stepSec = kit.command.WatchCommand.projectInt(cdir, "WATCH_STEP_SEC", 60, 15, 3600);
            out = fetch(pc.path("title").asText(chosen.get("name") + " 현황"), prom, metrics);
            out.put("rangeMin", rangeMin);
            out.put("stepSec", stepSec);
            out.put("selected", chosen.get("path"));
        } else if (legacy && ("".equals(selected) || projects.isEmpty())) {
            out = fetch(cfg.path("metricsTitle").asText("시스템 현황"), cfg.path("prometheus").asText(), cfg.path("metrics"));
            out.put("selected", "");
        } else if (!projects.isEmpty() && hasMetrics(cfg, projects.get(0))) {
            return read(projects, (String) projects.get(0).get("path"));
        } else {
            out = new LinkedHashMap<String, Object>();
            out.put("configured", false);
        }
        out.put("options", options);
        return out;
    }

    private static boolean hasMetrics(JsonNode cfg, Map<String, Object> p) {
        String prom = projectConfig(cfg, p).path("prometheus").asText((String) p.get("prometheus"));
        return prom != null && !prom.isEmpty();
    }

    private static Map<String, Object> option(String name, String path) {
        Map<String, Object> o = new LinkedHashMap<String, Object>();
        o.put("name", name);
        o.put("path", path);
        return o;
    }

    /** ui.json "projects"에서 폴더 경로나 폴더 이름으로 그 프로젝트 설정을 찾는다 */
    private static JsonNode projectConfig(JsonNode cfg, Map<String, Object> p) {
        JsonNode byPath = cfg.path("projects").path((String) p.get("path"));
        return byPath.isMissingNode() ? cfg.path("projects").path((String) p.get("name")) : byPath;
    }

    private int rangeMin = 30;
    private int stepSec = 60;

    private Map<String, Object> fetch(String title, String prom, JsonNode metrics) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("configured", true);
        out.put("title", title);
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        boolean reachable = true;
        long end = System.currentTimeMillis() / 1000;
        long start = end - rangeMin * 60L;
        for (JsonNode m : metrics) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("label", m.path("label").asText());
            item.put("unit", m.path("unit").asText(""));
            double scale = m.path("scale").asDouble(1);
            boolean lowerIsBetter = m.path("lowerIsBetter").asBoolean(true);
            item.put("lowerIsBetter", lowerIsBetter);
            List<Double> points = new ArrayList<Double>();
            if (reachable) {
                try {
                    String url = prom.replaceAll("/+$", "") + "/api/v1/query_range?query="
                            + URLEncoder.encode(m.path("query").asText(), "UTF-8")
                            + "&start=" + start + "&end=" + end + "&step=" + stepSec;
                    JsonNode res = get(url);
                    JsonNode values = res.path("data").path("result").path(0).path("values");
                    for (JsonNode v : values) {
                        String s = v.path(1).asText();
                        if (!"NaN".equals(s) && !s.contains("Inf")) {
                            points.add(Double.parseDouble(s) * scale);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    reachable = false;
                }
            }
            item.put("points", points);
            item.put("value", points.isEmpty() ? null : points.get(points.size() - 1));
            item.put("first", points.isEmpty() ? null : points.get(0));
            items.add(item);
        }
        out.put("reachable", reachable);
        out.put("items", items);
        return out;
    }

    private static JsonNode get(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(1500);
        conn.setReadTimeout(3000);
        if (conn.getResponseCode() != 200) {
            throw new IOException("prometheus " + conn.getResponseCode());
        }
        try (InputStream in = conn.getInputStream()) {
            return JSON.readTree(in);
        }
    }
}
