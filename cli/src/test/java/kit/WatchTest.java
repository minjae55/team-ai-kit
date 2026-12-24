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
                + "지표: `PROM_URL=http://localhost:9090`\nexport INCIDENT_DB_HOST=(확인 필요)\n"
                + "export WATCH_TARGETS=GET:/api/a=300,POST:/api/b=800\nexport WATCH_ERROR_RATE=1\n").getBytes(StandardCharsets.UTF_8));
        java.util.Map<String, String> env = AlertWatch.projectEnv(p);
        assertEquals("stylehub-perf-mysql", env.get("INCIDENT_DB_CONTAINER"));
        assertEquals(p.resolve("monitoring/.my.cnf").toString(), env.get("INCIDENT_DB_CNF"), "상대 경로는 프로젝트 기준");
        assertEquals("http://localhost:9090", env.get("PROM_URL"));
        assertNull(env.get("INCIDENT_DB_HOST"), "자리 표시는 건너뜀");
        assertEquals("GET:/api/a=300,POST:/api/b=800", env.get("WATCH_TARGETS"));
        assertEquals("1", env.get("WATCH_ERROR_RATE"));
    }

    @Test
    void activity_summary_strips_noise_and_keeps_first_sentence() {
        assertEquals("스테이징한 거 리뷰해줘.", kit.ui.UiData.summarizePrompt("(현재 시각: 2026-11-28T10:00)\n\n스테이징한 거 리뷰해줘. 그리고 테스트도", 40));
        assertEquals("(붙여 넣은 내용) 이거 봐줘", kit.ui.UiData.summarizePrompt("<pasted_content id=\"1\">긴 로그…</pasted_content id=\"1\"> 이거 봐줘", 40));
        assertEquals("가나다라마바사아자차…", kit.ui.UiData.summarizePrompt("가나다라마바사아자차카타파하", 10));
        assertEquals("링크 확인해줘", kit.ui.UiData.summarizePrompt("https://example.com/a 링크 확인해줘", 40));
    }

    @Test
    void test_db_line_becomes_one_next_chat_note_without_analysis() throws Exception {
        KitEnv env = new KitEnv(tmp, "x");
        AlertWatch w = new AlertWatch(env, new AlertWatch.Options());
        String line = "[00:08:07] ℹ [테스트 DB stylehub_test] 행 락 대기 19건 (감시 대상 stylehub 밖 → 분석 안 함, 끄려면 WATCH_TEST_DB=off)";
        w.otherDbNote("shop", line);
        w.otherDbNote("shop", line.replace("19건", "3건"));   // 테스트가 도는 동안 여러 번 나와도 한 줄만
        w.otherDbNote("shop", "[00:08:07] ⚠ 행 락 대기 19건");   // 대상 DB 알림은 여기서 다루지 않음
        Path pending = env.kitDir().resolve("reviews").resolve("pending");
        String note = new String(Files.readAllBytes(pending), StandardCharsets.UTF_8);
        assertEquals("[팀 AI 키트] 자동 감시(shop): [테스트 DB stylehub_test] 행 락 대기 19건 (00:08) · 감시 대상 DB 밖이라 분석하지 않았어요. 끄려면 프로젝트 AGENTS.md에 WATCH_TEST_DB=off\n", note);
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

    /** 가짜 watch.py: 시작 줄 → 알림 덩어리 2개(같은 쿼리) → 다른 줄. python 대신 sh 로 실행한다 */
    private kit.core.SlowQueryPoller fakePoller(String scriptBody, java.util.List<String> logs) throws Exception {
        Path proj = Files.createDirectories(tmp.resolve("shop"));
        Path script = tmp.resolve("watch.sh");
        Files.write(script, scriptBody.getBytes(StandardCharsets.UTF_8));
        kit.core.SlowQueryPoller.Options o = new kit.core.SlowQueryPoller.Options();
        o.project = proj;
        o.script = script;
        o.outDir = tmp.resolve("out");
        o.python = "sh";
        return new kit.core.SlowQueryPoller(o, new java.util.HashMap<String, String>(), logs::add);
    }

    @Test
    void poller_turns_watch_py_alert_blocks_into_alerts() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(kit.core.WindowsShortcut.isWindows(), "가짜 감시 스크립트가 sh 라 Windows에서는 못 돌린다");
        String block = "printf '[10:00:15] ⚠ 느린 쿼리 1종 (평균 200ms 이상)\\n  10:00:00~10:00:15 사이 느린 쿼리:\\n"
                + "  1. 평균 850ms × 12회, 합계 10.2초, 검사 행 1,200,000\\n     SELECT * FROM orders WHERE created_at > ?\\n"
                + "     실행 계획: type=ALL → 전체 스캔\\n'\n";
        java.util.List<String> logs = new java.util.ArrayList<String>();
        java.util.List<AlertWatch.Alert> got = new java.util.ArrayList<AlertWatch.Alert>();
        int code = fakePoller("echo '[10:00:00] 감시 시작: 쿼리 10종'\n" + block + "sleep 1\n"
                + block.replace("850ms × 12회", "910ms × 30회") + "sleep 1\necho '[10:00:45] 감시 끝'\n", logs).run(got::add);
        assertEquals(0, code);
        assertEquals(2, got.size(), "알림 덩어리마다 하나: " + got.size());
        AlertWatch.Alert a = got.get(0);
        assertEquals("느린 쿼리", a.name);
        assertTrue(a.text.contains("전체 스캔") && a.text.contains("SELECT * FROM orders"), a.text);
        assertEquals(a.key, got.get(1).key, "같은 쿼리는 숫자가 달라도 같은 알림 (쿨다운 단위)");
        assertTrue(logs.get(0).contains("감시 시작"), "알림이 아닌 줄은 기록만: " + logs);
    }

    @Test
    void poller_stops_after_many_db_failures() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(kit.core.WindowsShortcut.isWindows(), "가짜 감시 스크립트가 sh 라 Windows에서는 못 돌린다");
        java.util.List<String> logs = new java.util.ArrayList<String>();
        long t = System.currentTimeMillis();
        fakePoller("i=0; while [ $i -lt 100 ]; do echo \"[10:00:00] DB 조회 실패: connection refused\"; i=$((i+1)); sleep 0.05; done\n", logs)
                .run(x -> { });
        assertTrue(logs.stream().anyMatch(l -> l.contains("연속 실패해 감시를 끝냄")), logs.toString());
        assertTrue(System.currentTimeMillis() - t < 4000, "100번 다 기다리지 않고 끝냄");
    }

    @Test
    void auto_watch_only_for_projects_with_db_or_metrics_settings_and_one_per_project() throws Exception {
        Path plain = Files.createDirectories(tmp.resolve("plain"));
        Files.write(plain.resolve("AGENTS.md"), "# 규칙\nexport INCIDENT_DB_HOST=(확인 필요)\n".getBytes(StandardCharsets.UTF_8));
        Path shop = Files.createDirectories(tmp.resolve("shop"));
        Files.write(shop.resolve("AGENTS.md"), "export INCIDENT_DB_CONTAINER=shop-mysql\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(!kit.command.WatchCommandTestHook.watchable(plain), "자리 표시만 있으면 감시 안 함");
        assertTrue(kit.command.WatchCommandTestHook.watchable(shop));
        KitEnv env = new KitEnv(tmp.resolve("home"), "x");
        java.nio.channels.FileLock first = kit.command.WatchCommandTestHook.lock(env, shop);
        assertNotNull(first);
        assertNull(kit.command.WatchCommandTestHook.lock(env, shop), "프로젝트마다 감시는 하나");
        first.release();
        first.channel().close();
    }

    @Test
    void notification_uses_three_line_summary() {
        String r = "🍀 팀 스킬 **장애 원인 분석** · 지표 → DB\n\n**3줄 요약**\n1) GET /orders 전체 스캔\n2) 검사 행 120만\n3) 인덱스 제안\n\n## 근거\n…";
        assertEquals("1) GET /orders 전체 스캔\n2) 검사 행 120만\n3) 인덱스 제안", kit.command.WatchCommandTestHook.summary(r));
    }

    @Test
    void slack_uses_alert_message_block_when_present() {
        kit.core.AlertWatch.Alert a = new kit.core.AlertWatch.Alert();
        a.name = "느린 쿼리";
        String r = "**3줄 요약**\n1) a\n2) b\n3) c\n\n```alert\nℹ️ 조치 불필요 · 앱 쿼리 아님 (12:58 KST)\n\n📝 설명\n직접 실행한 조회입니다.\n\n수치  4회 · 평균 301ms\n```\n";
        assertEquals("*ℹ️ 조치 불필요 · 앱 쿼리 아님 (12:58 KST)*\n\n📝 설명\n직접 실행한 조회입니다.\n\n수치  4회 · 평균 301ms\n\n_자세히: 이 프로젝트의 Claude에게 \"방금 알림 자세히\" · 전체 분석 ~/.kit/alerts/_",
                kit.core.AlertWatch.slackText(a, r));
    }

    @Test
    void 항목_형식_알림은_키트가_짧고_일정한_모양으로_그린다() {
        kit.core.AlertWatch.Alert a = new kit.core.AlertWatch.Alert();
        a.name = "느린 쿼리";
        a.project = "stylehub";
        String r = "분석…\n\n```alert\n등급: ⚠️ 확인 필요\n제목: 주문 조회가 인덱스를 못 탐\n상황: 주문 수 조회가 평균 0.5초 걸렸어요\n"
                + "원인: 날짜 칼럼을 함수로 감싸 인덱스를 못 써요\n영향: 없음\n할 일: 범위 조건으로 바꾸세요\n수치: 5회 · 평균 512ms · 690만 행 검사\n"
                + "확인 못 함: 없음\n```\n";
        assertEquals("⚠️ *확인 필요* · 주문 조회가 인덱스를 못 탐  _12:00 · stylehub_\n\n"
                + "• *상황*  주문 수 조회가 평균 0.5초 걸렸어요\n• *원인*  날짜 칼럼을 함수로 감싸 인덱스를 못 써요\n"
                + "• *영향*  없음\n• *할 일*  범위 조건으로 바꾸세요\n\n📊 5회 · 평균 512ms · 690만 행 검사\n\n"
                + "_자세히: 이 프로젝트의 Claude에게 \"방금 알림 자세히\" · 전체 분석 ~/.kit/alerts/x.md_",
                kit.core.AlertWatch.slackText(a, r, "12:00", "x.md"), "확인 못 함이 없음이면 줄을 뺌");
        assertEquals("🚨", kit.core.AlertWatch.slackText(a, r.replace("⚠️ 확인 필요", "조치 필요"), "12:00", null).substring(0, 2));
        assertTrue(kit.core.AlertWatch.slackText(a, r.replace("⚠️ 확인 필요", "조치 불필요").replace("상황:", "무슨 일:"), "12:00", null).startsWith("ℹ️ *조치 불필요*"));
    }

    @Test
    void slack_falls_back_to_three_line_summary_without_alert_block() {
        kit.core.AlertWatch.Alert a = new kit.core.AlertWatch.Alert();
        a.name = "느린 쿼리";
        String r = "**3줄 요약**\n1) a\n2) b\n3) c\n";
        assertEquals("", kit.core.AlertWatch.alertMessage(r));
        assertTrue(kit.core.AlertWatch.slackText(a, r).startsWith("🔎 *자동 분석: 느린 쿼리*\n1) a\n2) b\n3) c"));
    }
}
