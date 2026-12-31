package kit.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        Files.write(tmp.resolve("docs/requirements/결제.md"), "---\ntitle: 결제 개편 요구사항\nstatus: 검토 중\nversion: v1.2\n---\n".getBytes(StandardCharsets.UTF_8));
        Files.write(tmp.resolve("docs/db/주문.md"), "# 그냥 마크다운\n".getBytes(StandardCharsets.UTF_8));
        Files.write(tmp.resolve("docs/db/old/숨김.md"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(tmp.resolve("docs/project-map.md"), "x".getBytes(StandardCharsets.UTF_8));
        List<Map<String, Object>> list = new DocsStore(tmp).list();
        assertEquals(2, list.size());
        Map<String, Object> req = list.stream().filter(m -> "requirements".equals(m.get("kind"))).findFirst().get();
        assertEquals("결제 개편 요구사항", req.get("title"));
        assertEquals("검토 중", req.get("status"));
        assertEquals("v1.2", req.get("version"));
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
}
