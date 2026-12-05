package kit;

import kit.core.AlertWatch;
import kit.core.KitEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WatchTest {

    @TempDir Path tmp;

    static final String GRAFANA = "{\"status\":\"firing\",\"title\":\"[FIRING:1] 슬로우 쿼리 발생\",\"alerts\":["
            + "{\"status\":\"firing\",\"labels\":{\"alertname\":\"슬로우 쿼리 발생\",\"instance\":\"mysqld-exporter:9104\"},"
            + "\"annotations\":{\"summary\":\"최근 5분 동안 1초를 넘긴 쿼리\"},\"startsAt\":\"2026-11-25T21:56:00+09:00\","
            + "\"values\":{\"A\":72},\"fingerprint\":\"abc123\"},"
            + "{\"status\":\"resolved\",\"labels\":{\"alertname\":\"커넥션 대기\"},\"fingerprint\":\"def\"}]}";

    @Test
    void parses_only_firing_alerts_with_labels_values_and_annotations() throws Exception {
        List<AlertWatch.Alert> a = AlertWatch.parse(GRAFANA);
        assertEquals(1, a.size(), "해결(resolved) 알림은 제외");
        assertEquals("슬로우 쿼리 발생", a.get(0).name);
        assertEquals("abc123", a.get(0).key);
        assertTrue(a.get(0).text.contains("A=72") && a.get(0).text.contains("summary: 최근 5분"), a.get(0).text);
    }

    @Test
    void reads_db_and_metrics_settings_from_project_agents_md() throws Exception {
        Path p = Files.createDirectories(tmp.resolve("proj"));
        Files.write(p.resolve("AGENTS.md"), ("```bash\nexport INCIDENT_DB_CONTAINER=stylehub-perf-mysql\n"
                + "export INCIDENT_DB_CNF=monitoring/.my.cnf   # 읽기 전용\nexport INCIDENT_DB_NAME=stylehub\n```\n"
                + "지표: `PROM_URL=http://localhost:9090`\nexport INCIDENT_DB_HOST=(확인 필요)\n").getBytes(StandardCharsets.UTF_8));
        java.util.Map<String, String> env = AlertWatch.projectEnv(p);
        assertEquals("stylehub-perf-mysql", env.get("INCIDENT_DB_CONTAINER"));
        assertEquals(p.resolve("monitoring/.my.cnf").toString(), env.get("INCIDENT_DB_CNF"), "상대 경로는 프로젝트 기준");
        assertEquals("http://localhost:9090", env.get("PROM_URL"));
        assertNull(env.get("INCIDENT_DB_HOST"), "자리 표시는 건너뜀");
    }

    @Test
    void activity_summary_strips_noise_and_keeps_first_sentence() {
        assertEquals("스테이징한 거 리뷰해줘.", kit.ui.UiData.summarizePrompt("(현재 시각: 2026-11-28T10:00)\n\n스테이징한 거 리뷰해줘. 그리고 테스트도", 40));
        assertEquals("(붙여 넣은 내용) 이거 봐줘", kit.ui.UiData.summarizePrompt("<pasted_content id=\"1\">긴 로그…</pasted_content id=\"1\"> 이거 봐줘", 40));
        assertEquals("가나다라마바사아자차…", kit.ui.UiData.summarizePrompt("가나다라마바사아자차카타파하", 10));
        assertEquals("링크 확인해줘", kit.ui.UiData.summarizePrompt("https://example.com/a 링크 확인해줘", 40));
    }

    @Test
    void same_alert_runs_once_per_cooldown_and_daily_cap_applies() throws Exception {
        AlertWatch.Options o = new AlertWatch.Options();
        o.cooldownMinutes = 30;
        o.maxPerDay = 2;
        AlertWatch w = new AlertWatch(new KitEnv(tmp, "x"), o);
        AlertWatch.Alert a = AlertWatch.parse(GRAFANA).get(0);
        long t = 1_000_000_000L;
        assertNull(w.admit(a, t));
        assertNotNull(w.admit(a, t + 10 * 60_000L), "쿨다운 안에서는 건너뜀");
        assertNull(w.admit(a, t + 31 * 60_000L), "쿨다운이 지나면 다시 분석");
        AlertWatch.Alert b = AlertWatch.parse(GRAFANA.replace("abc123", "zzz")).get(0);
        assertTrue(w.admit(b, t + 32 * 60_000L).contains("한도"), "24시간 한도");
    }

    @Test
    void webhook_runs_analysis_with_fake_claude_and_writes_result() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(kit.core.WindowsShortcut.isWindows(), "가짜 claude 가 sh 스크립트라 Windows에서는 못 돌린다");
        Path home = tmp.resolve("home");
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path fake = tmp.resolve("fake-claude.sh");
        Files.write(fake, ("#!/bin/sh\npwd > \"" + tmp.resolve("cwd.txt") + "\"\ncat <<'J'\n"
                + "{\"type\":\"result\",\"result\":\"## 요약\\n인덱스가 숨김 처리됨\\n## 원인 후보\\n### 1. INVISIBLE — 가능성 높음\",\"num_turns\":5,\"total_cost_usd\":0.3}\nJ\n")
                .getBytes(StandardCharsets.UTF_8));
        fake.toFile().setExecutable(true);
        // 가짜 Slack: ~/.kit/slack-webhook 파일만 있으면 kit watch 가 알아서 요약을 보낸다
        java.util.concurrent.atomic.AtomicReference<String> slack = new java.util.concurrent.atomic.AtomicReference<String>();
        com.sun.net.httpserver.HttpServer fakeSlack = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        fakeSlack.createContext("/", ex -> {
            slack.set(new String(readAll(ex.getRequestBody()), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        fakeSlack.start();
        Files.createDirectories(home.resolve(".kit"));
        Files.write(home.resolve(".kit/slack-webhook"), ("http://127.0.0.1:" + fakeSlack.getAddress().getPort() + "/hook").getBytes(StandardCharsets.UTF_8));
        kit.command.WatchCommandTestHook.prepare();
        int code = Main.run(new String[]{"--home", home.toString(), "watch", "--project", project.toString(), "--port", "47491",
                "--claude", fake.toString(), "--no-notify"});
        assertEquals(0, code);
        String token = new String(Files.readAllBytes(home.resolve(".kit/watch-token")), StandardCharsets.UTF_8).trim();
        try {
            assertEquals(403, post("http://127.0.0.1:47491/alert/wrong", GRAFANA), "토큰이 틀리면 거부");
            assertEquals(200, post("http://127.0.0.1:47491/alert/" + token, GRAFANA));
            assertEquals(200, post("http://127.0.0.1:47491/alert/" + token, GRAFANA), "같은 알림 두 번째는 받되 건너뜀");
            Path alerts = home.resolve(".kit/alerts");
            List<Path> files = null;
            for (int i = 0; i < 50; i++) {
                if (Files.isDirectory(alerts)) {
                    try (Stream<Path> s = Files.list(alerts)) {
                        files = s.collect(Collectors.toList());
                    }
                    if (!files.isEmpty()) {
                        break;
                    }
                }
                Thread.sleep(100);
            }
            assertNotNull(files);
            assertEquals(1, files.size(), "쿨다운으로 한 번만 분석");
            String doc = new String(Files.readAllBytes(files.get(0)), StandardCharsets.UTF_8);
            assertTrue(doc.contains("인덱스가 숨김 처리됨") && doc.contains("A=72") && doc.contains("5턴"), doc);
            assertEquals(project.toRealPath().toString(), new String(Files.readAllBytes(tmp.resolve("cwd.txt")), StandardCharsets.UTF_8).trim(),
                    "프로젝트 폴더에서 실행");
            for (int i = 0; i < 50 && slack.get() == null; i++) {
                Thread.sleep(100);
            }
            assertNotNull(slack.get(), "Slack 으로 보냄");
            assertTrue(slack.get().contains("자동 분석: 슬로우 쿼리 발생") && slack.get().contains("INVISIBLE") && slack.get().contains("인덱스가 숨김"), slack.get());

            java.util.Map<String, Object> item = kit.ui.UiData.alertItem(files.get(0).getFileName().toString(), doc);
            assertEquals("슬로우 쿼리 발생", item.get("title"));
            assertEquals("INVISIBLE", item.get("cause"));
            assertEquals(project.getFileName().toString(), item.get("project"), "어느 프로젝트의 분석인지");
            assertTrue(String.valueOf(item.get("summary")).contains("인덱스가 숨김"), String.valueOf(item.get("summary")));
        } finally {
            kit.command.WatchCommandTestHook.stop();
            fakeSlack.stop(0);
        }
    }

    static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static int post(String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        try (OutputStream os = c.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        return c.getResponseCode();
    }
}
