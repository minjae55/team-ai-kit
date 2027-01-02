package kit.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectRolesTest {
    @TempDir
    Path tmp;

    static Map<String, String> role(String name, String role, String area) {
        Map<String, String> r = new LinkedHashMap<String, String>();
        r.put("name", name);
        r.put("role", role);
        r.put("area", area);
        return r;
    }

    @Test
    void 역할표를_다른_절은_그대로_두고_넣고_바꾸고_지운다() throws Exception {
        Files.write(tmp.resolve("AGENTS.md"), "# shop\n\n## 구조\n- api/\n\n## 담당\n| 경로 | 담당 |\n".getBytes(StandardCharsets.UTF_8));
        List<Map<String, String>> roles = new ArrayList<Map<String, String>>();
        roles.add(role("민재", "백엔드", "결제·주문 | API"));
        roles.add(role("지수", "", ""));
        ProjectRoles.save(tmp, roles);
        String md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertTrue(md.contains("## 구조\n- api/") && md.contains("## 담당\n| 경로 | 담당 |"), md);
        List<Map<String, String>> back = ProjectRoles.read(md);
        assertEquals(1, back.size(), "역할이 빈 팀원은 안 쓴다");
        assertEquals("백엔드", back.get(0).get("role"));
        assertEquals("결제·주문 / API", back.get(0).get("area"), "칸 구분자는 바꿔 쓴다");

        roles.set(0, role("민재", "리드", "전체"));
        ProjectRoles.save(tmp, roles);
        md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertEquals(1, md.split("## 팀원 역할", -1).length - 1, "절은 하나만");
        assertEquals("리드", ProjectRoles.read(md).get(0).get("role"));

        ProjectRoles.save(tmp, new ArrayList<Map<String, String>>());
        md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertFalse(md.contains("팀원 역할"), md);
        assertTrue(md.contains("## 담당"), md);
    }

    @Test
    void 한_팀원이_역할을_여러_개_맡으면_한_칸에_쉼표로_남는다() throws Exception {
        List<Map<String, String>> roles = new ArrayList<Map<String, String>>();
        roles.add(role("민재", "백엔드, 프론트엔드", "주문"));
        ProjectRoles.save(tmp, roles);
        String md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertTrue(md.contains("| 민재 | 백엔드, 프론트엔드 | 주문 |"), md);
        assertEquals("백엔드, 프론트엔드", ProjectRoles.read(md).get(0).get("role"));
    }

    @Test
    void GitHub로_초대한_팀원은_역할이_비어도_남고_이름만_적은_빈_줄은_빠진다() throws Exception {
        List<Map<String, String>> roles = new ArrayList<Map<String, String>>();
        roles.add(role("@jisu-dev", "", ""));
        roles.add(role("빈줄", "", ""));
        ProjectRoles.save(tmp, roles);
        String md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertEquals(1, ProjectRoles.read(md).size(), md);
        assertEquals("@jisu-dev", ProjectRoles.read(md).get(0).get("name"));
    }

    @Test
    void 규칙_파일이_없으면_AGENTS_md를_만든다() throws Exception {
        List<Map<String, String>> roles = new ArrayList<Map<String, String>>();
        roles.add(role("민재", "프론트", ""));
        assertEquals("AGENTS.md", ProjectRoles.save(tmp, roles).getFileName().toString());
    }

    @Test
    void 규칙_한_줄을_고치고_지운다() throws Exception {
        Files.write(tmp.resolve("AGENTS.md"), "# a\n\n## 팀 규칙\n\n- 예외를 삼키지 않는다\n  - 금액은 BigDecimal\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(ProjectRules.edit(tmp, "- 금액은 BigDecimal", "- 금액은 BigDecimal로 계산한다 (이유: 오차)"));
        String md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertTrue(md.contains("\n  - 금액은 BigDecimal로 계산한다 (이유: 오차)\n"), "들여쓰기는 그대로: " + md);
        assertTrue(ProjectRules.edit(tmp, "- 예외를 삼키지 않는다", ""));
        md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertFalse(md.contains("삼키지"), md);
        assertFalse(ProjectRules.edit(tmp, "- 없는 줄", "- x"), "없는 줄은 건드리지 않는다");
    }

    @Test
    void 규칙_편집기로_저장해도_팀원_역할_표는_남는다() throws Exception {
        List<Map<String, String>> roles = new ArrayList<Map<String, String>>();
        roles.add(role("민재", "백엔드", "주문"));
        ProjectRoles.save(tmp, roles);
        ProjectRules.save(tmp, "# a\n\n## 팀 규칙\n\n- 새 규칙\n", true);
        String md = new String(Files.readAllBytes(tmp.resolve("AGENTS.md")), StandardCharsets.UTF_8);
        assertTrue(md.contains("- 새 규칙") && md.contains("| 민재 | 백엔드 | 주문 |"), md);
    }

    @Test
    void 워크트리_폴더는_원래_저장소로_묶고_앱_임시_폴더는_뺀다() {
        assertEquals("/Users/a/shop", Projects.mainRepo("/Users/a/shop/.claude/worktrees/notices-sync"));
        assertEquals("C:\\w\\shop", Projects.mainRepo("C:\\w\\shop\\.codex\\worktrees\\fix-1"));
        assertEquals("/Users/a/shop", Projects.mainRepo("/Users/a/shop"));
        assertTrue(Projects.isAppScratch("/Users/a/Library/Application Support/Claude/scratch-workspaces/x/y"));
        assertFalse(Projects.isAppScratch("/Users/a/shop"));
    }
}
