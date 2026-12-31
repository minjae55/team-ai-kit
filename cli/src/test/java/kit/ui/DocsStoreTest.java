package kit.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocsStoreTest {

    @TempDir Path tmp;

    @Test
    void 새_회의록은_날짜_제목_이름으로_만들고_같은_이름이면_번호를_붙인다() throws Exception {
        DocsStore s = new DocsStore(tmp);
        String text = "---\ntype: meetings\ntitle: 주간 회의 / 결제\nstatus: 진행 중\n---\n## 안건\n";
        Map<String, Object> a = s.save("", "meetings", "주간 회의 / 결제", text, 0);
        Map<String, Object> b = s.save(null, "meetings", "주간 회의 / 결제", text, 0);
        assertEquals("meetings/" + LocalDate.now() + "-주간-회의-결제.md", a.get("path"));
        assertEquals("meetings/" + LocalDate.now() + "-주간-회의-결제-2.md", b.get("path"));
        assertEquals(text, new String(Files.readAllBytes(tmp.resolve("docs").resolve((String) a.get("path"))), StandardCharsets.UTF_8));
    }

    @Test
    void 목록은_속성_줄에서_제목과_상태를_읽고_없으면_파일_이름을_쓴다() throws Exception {
        Files.createDirectories(tmp.resolve("docs/requirements"));
        Files.createDirectories(tmp.resolve("docs/db/old"));
        Files.write(tmp.resolve("docs/requirements/결제.md"), "---\ntitle: 결제 개편 요구사항\nicon: 📋\nstatus: 검토 중\nversion: v1.2\n---\n".getBytes(StandardCharsets.UTF_8));
        Files.write(tmp.resolve("docs/db/주문.md"), "# 그냥 마크다운\n".getBytes(StandardCharsets.UTF_8));
        Files.write(tmp.resolve("docs/db/old/숨김.md"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(tmp.resolve("docs/project-map.md"), "x".getBytes(StandardCharsets.UTF_8));
        List<Map<String, Object>> list = new DocsStore(tmp).list();
        assertEquals(2, list.size());
        Map<String, Object> req = list.stream().filter(m -> "requirements".equals(m.get("kind"))).findFirst().get();
        assertEquals("결제 개편 요구사항", req.get("title"));
        assertEquals("검토 중", req.get("status"));
        assertEquals("v1.2", req.get("version"));
        assertEquals("📋", req.get("icon"));
        assertEquals("주문", list.stream().filter(m -> "db".equals(m.get("kind"))).findFirst().get().get("title"));
    }

    @Test
    void 열었을_때보다_먼저_바뀐_문서는_덮어쓰지_않는다() throws Exception {
        DocsStore s = new DocsStore(tmp);
        Map<String, Object> a = s.save("", "db", "주문 테이블", "v1", 0);
        String rel = (String) a.get("path");
        long base = (Long) s.read(rel).get("modified");
        Files.setLastModifiedTime(tmp.resolve("docs").resolve(rel), FileTime.fromMillis(base + 5000));   // git pull 등으로 바뀜
        assertThrows(IllegalStateException.class, () -> s.save(rel, "db", "주문 테이블", "v2", base));
        assertEquals("v1", s.read(rel).get("text"));
        long now = (Long) s.read(rel).get("modified");
        s.save(rel, "db", "주문 테이블", "v2", now);
        assertEquals("v2", s.read(rel).get("text"));
    }

    @Test
    void docs_종류_폴더_밖은_읽지도_쓰지도_않는다() throws Exception {
        Files.write(tmp.resolve("secret.md"), "x".getBytes(StandardCharsets.UTF_8));
        DocsStore s = new DocsStore(tmp);
        for (String bad : new String[]{"../secret.md", "meetings/../../secret.md", "meetings/a/b.md", "other/a.md", "meetings/a.txt", "meetings\\..\\x.md", ""}) {
            assertThrows(IllegalArgumentException.class, () -> s.read(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> s.save("", "../x", "t", "x", 0));
        assertFalse(Files.exists(tmp.resolve("x")));
        assertTrue(DocsStore.slug("../../etc/passwd").indexOf('/') < 0);
    }

    @Test
    void 첨부는_docs_assets에_시각_이름으로_저장하고_이미지_영상만_받는다() throws Exception {
        DocsStore s = new DocsStore(tmp);
        Map<String, Object> a = s.saveAsset("C:\\Users\\me\\화면 캡처.PNG", new ByteArrayInputStream(new byte[]{1, 2, 3}));
        String rel = (String) a.get("path");
        assertTrue(rel.matches("assets/\\d{8}-\\d{6}-화면-캡처\\.png"), rel);
        assertEquals(3L, a.get("size"));
        assertEquals(3, Files.size(s.asset(rel)));
        assertEquals("image/png", DocsStore.mime(s.asset(rel)));
        Map<String, Object> b = s.saveAsset("화면 캡처.png", new ByteArrayInputStream(new byte[]{4}));
        assertFalse(rel.equals(b.get("path")));
        assertThrows(IllegalArgumentException.class, () -> s.saveAsset("x.svg", new ByteArrayInputStream(new byte[]{1})));
        assertThrows(IllegalArgumentException.class, () -> s.saveAsset("x.exe", new ByteArrayInputStream(new byte[]{1})));
        assertThrows(IllegalArgumentException.class, () -> s.saveAsset("empty.mp4", new ByteArrayInputStream(new byte[0])));
        try (java.util.stream.Stream<Path> left = Files.list(tmp.resolve("docs/assets"))) {
            assertEquals(2, left.count());   // 실패한 업로드의 임시 파일이 남지 않는다
        }
    }

    @Test
    void 첨부_경로는_docs_assets_바로_아래_이미지_영상만() throws Exception {
        Files.write(tmp.resolve("secret.png"), new byte[]{1});
        Files.createDirectories(tmp.resolve("docs/meetings"));
        Files.write(tmp.resolve("docs/meetings/a.md"), new byte[]{1});
        DocsStore s = new DocsStore(tmp);
        for (String bad : new String[]{"../secret.png", "assets/../../secret.png", "meetings/a.md", "assets/a/b.png", "assets/x.md", "secret.png"}) {
            assertThrows(IllegalArgumentException.class, () -> s.asset(bad), bad);
        }
    }

    @Test
    void SQL은_DB_설계_문서_옆에_문법별_파일로_저장한다() throws Exception {
        DocsStore s = new DocsStore(tmp);
        String rel = (String) s.save("", "db", "주문 테이블", "---\ntitle: 주문 테이블\n---\n", 0).get("path");
        assertEquals("db/주문-테이블.mysql.sql", s.saveSql(rel, "mysql", "CREATE TABLE a (id INT);").get("path"));
        assertEquals("CREATE TABLE a (id INT);", new String(Files.readAllBytes(tmp.resolve("docs/db/주문-테이블.mysql.sql")), StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> s.saveSql(rel, "oracle", "x"));
        String meeting = (String) s.save("", "meetings", "회의", "x", 0).get("path");
        assertThrows(IllegalArgumentException.class, () -> s.saveSql(meeting, "mysql", "x"));
        assertThrows(IllegalArgumentException.class, () -> s.saveSql("db/../../x.md", "mysql", "x"));
    }

    @Test
    void 마이그레이션은_Flyway_폴더에_다음_번호로_새로_만든다() throws Exception {
        DocsStore s = new DocsStore(tmp);
        Path fw = tmp.resolve("src/main/resources/db/migration");
        Files.createDirectories(fw);
        Files.write(fw.resolve("V1__init.sql"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(fw.resolve("V2_1__add_index.sql"), "x".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(tmp.resolve("build/resources/main/db/migration"));   // 빌드 결과 폴더는 무시
        Map<String, Object> r = s.saveMigration("Orders memo 추가!", "ALTER TABLE orders ADD COLUMN memo TEXT;");
        assertEquals("src/main/resources/db/migration/V3__orders_memo.sql", r.get("path"));
        assertEquals(true, r.get("flyway"));
        assertEquals("V4__schema_change.sql", s.migrationInfo("한글만").get("name"));
        assertEquals("ALTER TABLE orders ADD COLUMN memo TEXT;", new String(Files.readAllBytes(fw.resolve("V3__orders_memo.sql")), StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> s.saveMigration("x", ""));
    }

    @Test
    void Flyway_폴더가_없으면_docs_db_migrations에_V1부터() throws Exception {
        DocsStore s = new DocsStore(tmp);
        assertEquals("docs/db/migrations/V1__users.sql", s.saveMigration("users", "CREATE TABLE users (id INT);").get("path"));
        assertEquals(false, s.migrationInfo("a").get("flyway"));
        assertEquals("V2__a.sql", s.migrationInfo("a").get("name"));
    }
}
