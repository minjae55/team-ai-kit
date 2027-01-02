package kit.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import kit.core.AlertWatch;
import kit.core.DbDetect;
import kit.core.KitEnv;

class SlowWatchTest {
    @TempDir
    Path tmp;

    private Path project(String name) throws Exception {
        Path d = tmp.resolve(name);
        Files.createDirectories(d);
        return d;
    }

    private static void write(Path f, String s) throws Exception {
        Files.write(f, s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void 빌드_파일로_DB_종류를_찾는다() throws Exception {
        Path my = project("my"), pg = project("pg"), both = project("both"), none = project("none");
        write(my.resolve("build.gradle"), "runtimeOnly 'com.mysql:mysql-connector-j'");
        write(pg.resolve("docker-compose.yml"), "services:\n  db:\n    image: postgres:16\n");
        write(both.resolve("pom.xml"), "<artifactId>postgresql</artifactId><artifactId>mysql-connector-j</artifactId>");
        assertEquals("mysql", DbDetect.detect(my));
        assertEquals("postgres", DbDetect.detect(pg));
        assertNull(DbDetect.detect(both), "둘 다 있으면 고르지 않는다");
        assertNull(DbDetect.detect(none));
        write(pg.resolve("docker-compose.yml"), "services:\n  redis:\n    image: redis:7\n    container_name: cache\n  db:\n    image: postgres:16\n    container_name: shop-db\n");
        assertEquals("shop-db", DbDetect.container(pg), "DB 이미지인 서비스의 컨테이너 이름");
    }

    @Test
    void 종류를_안_적으면_감지한_종류로_감시한다() throws Exception {
        Path pg = project("pg");
        write(pg.resolve("build.gradle"), "runtimeOnly 'org.postgresql:postgresql'");
        write(pg.resolve("AGENTS.md"), "- `INCIDENT_DB_CNF=db.cnf`\n");
        assertEquals("postgres", AlertWatch.projectEnv(pg).get("INCIDENT_DB_TYPE"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void 켜려면_더_필요한_설정을_알려_준다() throws Exception {
        KitEnv env = new KitEnv(tmp.resolve("home"), "unused");
        Path pg = project("shop");
        write(pg.resolve("build.gradle"), "runtimeOnly 'org.postgresql:postgresql'");
        Map<String, Object> s = SlowWatch.status(env, pg);
        assertEquals("postgres", s.get("db"));
        assertEquals(java.util.Arrays.asList("cnf", "name"), s.get("missing"));
        assertFalse((Boolean) s.get("running"));

        write(pg.resolve("db.cnf"), "user=ro\n");   // kit-allow: 가짜 접속 파일 (비밀번호 없음)
        write(pg.resolve("AGENTS.md"), "- `INCIDENT_DB_CNF=db.cnf`\n- `INCIDENT_DB_NAME=shop`\n");
        assertTrue(((List<String>) SlowWatch.status(env, pg).get("missing")).isEmpty());

        Map<String, Object> plain = SlowWatch.status(env, project("plain"));
        assertNull(plain.get("db"), "DB 흔적이 없어도 탭·스위치는 보인다");
        assertTrue(((List<String>) plain.get("missing")).contains("type"));
    }

    @Test
    void 설정_줄은_있던_값을_바꾸고_없는_키만_절에_붙인다() {
        Map<String, String> kv = new java.util.LinkedHashMap<String, String>();
        kv.put("INCIDENT_DB_TYPE", "postgres");
        kv.put("INCIDENT_DB_CNF", "/h/.kit/db/shop.cnf");
        kv.put("INCIDENT_DB_CONTAINER", "");
        String md = WatchSetup.withSettings("# shop\n\n- `INCIDENT_DB_TYPE=mysql`\n\n## 팀 규칙\n\n- a\n", kv);
        assertTrue(md.contains("`INCIDENT_DB_TYPE=postgres`") && !md.contains("=mysql"), md);
        assertTrue(md.contains("## 느린 쿼리 감시\n\n- `INCIDENT_DB_CNF=/h/.kit/db/shop.cnf`\n"), md);
        assertFalse(md.contains("CONTAINER"), "빈 값은 넣지 않는다");
        assertEquals(md, WatchSetup.withSettings(md, kv), "두 번 해도 같다");
    }

    @Test
    void 접속_정보_파일은_나만_읽고_client_절로_쓴다() throws Exception {
        Path f = tmp.resolve("db/shop.cnf");
        WatchSetup.writeCnf(f, "ro", "pw");   // kit-allow: 가짜 비밀번호
        assertEquals("[client]\nuser=ro\npassword=pw\n", new String(Files.readAllBytes(f), StandardCharsets.UTF_8));   // kit-allow: 가짜 비밀번호
        if (!System.getProperty("os.name").toLowerCase().contains("win")) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
        }
    }

    @Test
    void 홈_아래_접속_파일은_물결로_적고_다시_풀린다() throws Exception {
        Path cnf = java.nio.file.Paths.get(System.getProperty("user.home"), ".kit", "db", "shop.cnf");
        assertEquals("~/.kit/db/shop.cnf", WatchSetup.shownPath(cnf));
        Path p = project("tilde");
        write(p.resolve("AGENTS.md"), "- `INCIDENT_DB_CNF=~/.kit/db/shop.cnf`\n");
        assertEquals(cnf.toString(), AlertWatch.projectEnv(p).get("INCIDENT_DB_CNF"));
    }

    @Test
    void 접속_실패_이유를_나눈다() {
        assertEquals("auth", WatchSetup.reason("ERROR 1045 (28000): Access denied for user 'ro'@'localhost'"));
        assertEquals("perm", WatchSetup.reason("ERROR 1142 (42000): SELECT command denied to user 'ro'"));
        assertEquals("ext", WatchSetup.reason("ERROR:  relation \"pg_stat_statements\" does not exist"));
        assertEquals("conn", WatchSetup.reason("Error response from daemon: No such container: shop-db"));
    }

    @Test
    void compose와_Spring_설정에서_개발용_접속_정보를_찾는다() throws Exception {
        Path a = project("compose");
        write(a.resolve("docker-compose.yml"), "services:\n  app:\n    image: shop-app\n  db:\n    image: mysql:8\n    container_name: shop-db\n"
                + "    environment:\n      MYSQL_ROOT_PASSWORD: ${DB_ROOT:-devroot}\n      MYSQL_DATABASE: shop\n");   // kit-allow: 가짜 개발 비밀번호
        Map<String, String> c = DbCreds.find(a);
        assertEquals("mysql", c.get("db"));
        assertEquals("root", c.get("user"));
        assertEquals("devroot", c.get("password"));   // kit-allow: 가짜 개발 비밀번호
        assertEquals("shop-db", c.get("container"));

        Path b = project("spring");
        Files.createDirectories(b.resolve("src/main/resources"));
        write(b.resolve("src/main/resources/application.yml"), "spring:\n  datasource:\n    url: jdbc:postgresql://localhost:5433/admin\n    username: admin\n    password: admin1\n");   // kit-allow: 가짜 개발 비밀번호
        c = DbCreds.find(b);
        assertEquals("postgres", c.get("db"));
        assertEquals("5433", c.get("port"));
        assertEquals("admin", c.get("name"));

        Path prod = project("prod");
        Files.createDirectories(prod.resolve("src/main/resources"));
        write(prod.resolve("src/main/resources/application.yml"), "url: jdbc:mysql://db.prod.internal:3306/shop\nusername: app\npassword: ${DB_PASSWORD}\n");
        assertNull(DbCreds.find(prod), "이 PC 밖의 DB, 값이 없는 변수는 쓰지 않는다");
    }

    @Test
    void 감시가_잡은_느린_쿼리를_최근_것부터_읽는다() throws Exception {
        Path f = project("watch").resolve("alerts.md");
        write(f, "# 감시 기록 2027-01-01 23:50:00 시작\n\n- 기준: 평균 200ms 이상 쿼리\n\n```\n"
                + "[23:55:10] ⚠ 느린 쿼리 1종 (평균 200ms 이상)\n  23:54:55~23:55:10 사이 느린 쿼리:\n"
                + "  1. 평균 340ms (감시 전 평균 20ms) × 12회, 합계 4.08초, 검사 행 12.0k, 인덱스 미사용 12회\n"
                + "     SELECT * FROM orders WHERE member_id = ?\n     실행 계획: type=ALL rows=12000\n```\n\n```\n"
                + "[00:01:02] ℹ 직접 조회: 느린 쿼리 1종 (이 간격에 앱 계정 실행 0, 앱 영향 없음 → 분석 생략)\n"
                + "  1. 평균 1.20초 × 1회, 합계 1.20초\n     SELECT COUNT(*) FROM order_item\n```\n");
        List<Map<String, Object>> l = SlowWatch.found(f, 5);
        assertEquals(2, l.size());
        assertEquals("direct", l.get(0).get("kind"));
        assertEquals("2027-01-02T00:01", l.get(0).get("time"), "자정을 넘기면 다음 날");
        assertEquals("slow", l.get(1).get("kind"));
        assertEquals(340.0, l.get(1).get("avgMs"));
        assertEquals(20.0, l.get(1).get("beforeMs"));
        assertEquals(1200.0, l.get(0).get("avgMs"), "초도 ms 로");
        assertEquals(12, l.get(1).get("count"));
        assertEquals("SELECT * FROM orders WHERE member_id = ?", l.get(1).get("sql"));
        assertEquals("type=ALL rows=12000", l.get(1).get("plan"));
        assertEquals(4080.0, l.get(1).get("totalMs"));
        assertEquals("검사 행 12.0k, 인덱스 미사용 12회", l.get(1).get("extra"));
    }

    @Test
    void 이미_있는_Prometheus_설정을_찾는다() throws Exception {
        Path a = project("prom");
        Files.createDirectories(a.resolve("monitoring"));
        write(a.resolve("monitoring/compose.yaml"), "services:\n  prometheus:\n    image: prom/prometheus\n    ports:\n      - \"19091:9090\"\n");
        Map<String, Object> p = PromDetect.find(a);
        assertEquals("http://localhost:19091", p.get("url"));
        assertEquals("monitoring/compose.yaml", p.get("source"));
        assertEquals(false, p.get("up"), "안 떠 있으면 연결하지 않고 켜 달라고 한다");
        assertNull(PromDetect.find(project("none")), "단서가 없으면 AI로 만들지 묻는다");
    }

    @Test
    void 컨테이너_상태를_두_가지_형식으로_읽고_종류를_나눈다() throws Exception {
        assertEquals(2, Containers.parsePs("[{\"Service\":\"db\",\"State\":\"running\"},{\"Service\":\"app\",\"State\":\"exited\"}]").size());
        assertEquals("running", Containers.parsePs("{\"Service\":\"db\",\"State\":\"running\"}\n{\"Service\":\"prom\",\"State\":\"exited\"}").get(0).path("State").asText());
        assertEquals("db", Containers.kind("mysql:8"));
        assertEquals("monitoring", Containers.kind("prom/prometheus"));
        assertEquals("app", Containers.kind("shop-app"));

        Path a = project("ct");
        Files.createDirectories(a.resolve("monitoring"));
        write(a.resolve("docker-compose.yml"), "services:\n  db:\n    image: mysql:8\n");
        write(a.resolve("monitoring/compose.yaml"), "services:\n  prometheus:\n    image: prom/prometheus\n");
        assertEquals(java.util.Arrays.asList("docker-compose.yml", "monitoring/compose.yaml"), Containers.files(a));
        Map<String, Object> r = Containers.act(null, a, "../x.yml", "up", "");
        assertEquals(false, r.get("ok"), "프로젝트 밖 파일은 실행하지 않는다");
        assertEquals(false, Containers.act(null, a, "docker-compose.yml", "down", "").get("ok"), "지우기 같은 다른 동작은 받지 않는다");
        assertEquals(false, Containers.act(null, a, "docker-compose.yml", "up", "db; rm -rf /").get("ok"), "서비스 이름 검사");   // kit-allow: 막히는지 보는 입력
    }

    @Test
    void 팀_목표값과_간격을_AGENTS에서_읽고_범위_밖이면_기본값() throws Exception {
        Path a = project("targets");
        write(a.resolve("AGENTS.md"), "## 느린 쿼리 감시\n\n- `WATCH_SLOW_MS=120`\n- `WATCH_INTERVAL=1`\n- `WATCH_P95_MS=300`\n");
        assertEquals(120, kit.command.WatchCommand.projectInt(a, "WATCH_SLOW_MS", 200, 1, 600000));
        assertEquals(15, kit.command.WatchCommand.projectInt(a, "WATCH_INTERVAL", 15, 5, 3600), "5초보다 짧은 간격은 기본값");
        assertEquals(60, kit.command.WatchCommand.projectInt(a, "WATCH_STEP_SEC", 60, 15, 3600), "없으면 기본값");
        assertEquals(300, kit.command.WatchCommand.projectInt(a, "WATCH_P95_MS", 0, 1, 600000), "숫자가 든 키도 읽는다");
        Map<String, String> kv = new java.util.LinkedHashMap<String, String>();
        kv.put("WATCH_SLOW_MS", "150");
        String t = WatchSetup.withSettings(new String(Files.readAllBytes(a.resolve("AGENTS.md")), java.nio.charset.StandardCharsets.UTF_8), kv);
        assertTrue(t.contains("WATCH_SLOW_MS=150") && !t.contains("WATCH_SLOW_MS=120"), "같은 줄을 바꾼다");
    }
}
