package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kit.core.KitEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Codex·Gemini 출력 변환. 자료는 실제 CLI(codex-cli 0.174, gemini 0.74)를 돌려 받은 출력이다 */
class AgentEventsTest {

    static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path tmp;

    @AfterEach
    void reset() {
        ChatRunner.EXE_OVERRIDE.clear();
    }

    static String resource(String name) {
        try (InputStream in = AgentEventsTest.class.getResourceAsStream("/agent-events/" + name);
             Scanner sc = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
            return sc.hasNext() ? sc.next() : "";
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<Map<String, Object>> parse(String tool, String text, AgentEvents.Parser p) throws Exception {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (String line : text.split("\\R")) {
            if (!line.trim().startsWith("{")) {
                continue;
            }
            JsonNode d = JSON.readTree(line);
            out.addAll(p.line(d));
        }
        out.addAll(p.end());
        return out;
    }

    static List<String> kinds(List<Map<String, Object>> ev) {
        List<String> k = new ArrayList<String>();
        for (Map<String, Object> e : ev) {
            k.add((String) e.get("kind"));
        }
        return k;
    }

    @Test
    void codex_정상_출력() throws Exception {
        AgentEvents.Parser p = new AgentEvents.Parser("codex");
        List<Map<String, Object>> ev = parse("codex", resource("codex-ok.jsonl"), p);
        assertEquals("01a2c4bc-39ed-78b3-845d-3b8ae6ef0a86", p.sessionId);
        assertEquals(Arrays.asList("text", "tool", "text", "result"), kinds(ev));
        assertEquals("명령 실행: Get-Content -LiteralPath README.md -TotalCount 1 -Encoding UTF8", ev.get(1).get("text"), "powershell 껍데기는 벗긴다");
        assertEquals("`# 계산기`", ev.get(2).get("text"));
        Map<String, Object> r = ev.get(3);
        assertEquals(Boolean.TRUE, r.get("ok"));
        assertEquals(51815L + 70L, r.get("tokens"));
        assertTrue(((List<?>) r.get("denials")).isEmpty());
    }

    @Test
    void codex_실패는_오류와_실패_결과로() throws Exception {
        AgentEvents.Parser p = new AgentEvents.Parser("codex");
        List<Map<String, Object>> ev = parse("codex", resource("codex-fail.jsonl"), p);
        assertEquals(Arrays.asList("info", "error", "result"), kinds(ev), "모델 경고는 정보로, 실패는 오류로");
        assertEquals(Boolean.FALSE, ev.get(2).get("ok"));
        assertTrue(((String) ev.get(1).get("text")).contains("not supported"));
    }

    @Test
    void gemini_정상_출력과_조각난_답_합치기() throws Exception {
        AgentEvents.Parser p = new AgentEvents.Parser("gemini");
        List<Map<String, Object>> ev = parse("gemini", resource("gemini-ok.jsonl"), p);
        assertEquals("556e542a-0915-4028-a6e8-47a819c6a056", p.sessionId);
        assertEquals(Arrays.asList("tool", "text", "result"), kinds(ev), "사용자 메시지는 로그에 다시 넣지 않는다");
        assertEquals("파일 읽음: README.md", ev.get(0).get("text"));
        assertEquals(32506L, ev.get(2).get("tokens"));

        AgentEvents.Parser q = new AgentEvents.Parser("gemini");
        List<Map<String, Object>> parts = parse("gemini", String.join("\n",
                "{\"type\":\"message\",\"role\":\"assistant\",\"content\":\"첫 \",\"delta\":true}",
                "{\"type\":\"message\",\"role\":\"assistant\",\"content\":\"조각\",\"delta\":true}",
                "{\"type\":\"tool_use\",\"tool_name\":\"write_file\",\"tool_id\":\"t1\",\"parameters\":{\"file_path\":\"A.java\"}}",
                "{\"type\":\"tool_result\",\"tool_id\":\"t1\",\"status\":\"error\",\"error\":{\"type\":\"x\",\"message\":\"Tool execution denied by policy.\"}}",
                "{\"type\":\"result\",\"status\":\"success\",\"stats\":{\"total_tokens\":10}}"), q);
        assertEquals(Arrays.asList("text", "tool", "denied", "result"), kinds(parts));
        assertEquals("첫 조각", parts.get(0).get("text"));
        assertEquals(1, ((List<?>) parts.get(3).get("denials")).size(), "막힌 작업은 승인 대기로 이어지게 남긴다");
    }

    @Test
    void gemini_사용량_초과는_실패로() throws Exception {
        List<Map<String, Object>> ev = parse("gemini", resource("gemini-quota.jsonl"), new AgentEvents.Parser("gemini"));
        assertEquals(Arrays.asList("error", "result"), kinds(ev));
        assertTrue(((String) ev.get(0).get("text")).contains("quota"), "CLI가 준 이유를 그대로 보여 준다");
        assertEquals(Boolean.FALSE, ev.get(1).get("ok"));
    }

    @Test
    void 파워셸_껍데기_벗기기() {
        assertEquals("rg --files -g 'README*'", AgentEvents.shortCommand("\"C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe\" -Command \"rg --files -g 'README*'\""));
        assertEquals("Get-Content a.txt", AgentEvents.shortCommand("powershell.exe -Command 'Get-Content a.txt'"));
        assertEquals("git status", AgentEvents.shortCommand("git status"));
    }

    @Test
    void 막힌_명령은_그_명령_그대로만_허용_규칙으로_바꾸고_위험한_것은_만들지_않는다() throws Exception {
        ObjectMapper m = new ObjectMapper();
        assertEquals(Arrays.asList("Bash(~/.kit/bin/kit notices)", "Bash(echo done)"),
                ChatRunner.allowRules("Bash", m.readTree("{\"command\":\"~/.kit/bin/kit notices 2>&1 | head -40; echo done\"}")),
                "출력 돌리기는 빼고, 이미 열린 head는 버튼을 만들지 않는다");
        assertEquals(Arrays.asList("Bash(ls)"), ChatRunner.allowRules("Bash", m.readTree("{\"command\":\"rm -rf build && ls\"}")), "rm은 빼고");
        assertTrue(ChatRunner.allowRules("Edit", m.readTree("{\"file_path\":\"/a\"}")).isEmpty(), "파일 수정은 권한 단계로");
        assertTrue(ChatRunner.allowRules("Bash", m.readTree("{\"command\":\"echo a,b\"}")).isEmpty(), "쉼표는 목록을 깨뜨린다");
        // 실제로 막혔던 명령: 괄호 묶음을 풀어야 버튼을 누른 뒤 이어서 돌 수 있다
        assertEquals(Arrays.asList("Bash(python tools/validate_skills.py)", "Bash(python tools/check_security.py)"),
                ChatRunner.allowRules("Bash", m.readTree("{\"command\":\"(python tools/validate_skills.py 2>&1 | tail -3; python tools/check_security.py 2>&1 | tail -3)\"}")));
        assertEquals(Arrays.asList("Bash(./gradlew test -q)", "Bash(awk '{t+=$2;s+=$4} END{print t}' r.txt)"),
                ChatRunner.allowRules("Bash", m.readTree("{\"command\":\"cd /c/p/cli && ./gradlew test -q 2>&1 | tail -30; ls b/*.xml | wc -l; awk '{t+=$2;s+=$4} END{print t}' r.txt\"}")),
                "cd·이미 열린 명령·와일드카드는 빼고, 따옴표 안의 ;에서 나누지 않는다");
        StringBuilder add = new StringBuilder("git add");
        for (int i = 0; i < 11; i++) {
            add.append(" cli/src/main/java/kit/ui/SomeLongClassName").append(i).append(".java");
        }
        assertTrue(add.length() > 400);
        assertEquals(Arrays.asList("Bash(" + add + ")"), ChatRunner.allowRules("Bash", JSON.createObjectNode().put("command", add.toString())),
                "파일을 여러 개 고른 긴 git add도 허용 버튼이 떠야 한다 (400자에서 잘려 버튼 없이 막혔다)");
        for (String bad : Arrays.asList("Bash(git push origin main)", "Bash(curl http://x)", "Bash(sudo ls)", "Bash(ls *)",
                "Bash(echo $(cat .env))", "Read(.env)", "Bash()", "Bash(a\nb)")) {
            assertFalse(ChatRunner.isAllowRule(bad), bad);
        }
        String[] t = new ChatRunner(new KitEnv(tmp, "unused")).tools("read", Arrays.asList("Bash(npx tsc --noEmit)", "Bash(rm -rf /)", "Edit"));
        assertTrue(t[0].contains("Bash(npx tsc --noEmit)"), t[0]);
        assertFalse(t[0].contains("rm -rf") || t[0].contains(",Edit"), "검사를 통과한 규칙만 더한다: " + t[0]);
        assertTrue(t[1].contains("Bash(rm *)"), "막는 목록은 그대로");
    }

    @Test
    void 웹_도구는_검색_하나와_사이트_단위로만_항상_허용한다() throws Exception {
        ObjectMapper m = new ObjectMapper();
        assertEquals(Arrays.asList("WebSearch"), ChatRunner.allowRules("WebSearch", m.readTree("{\"query\":\"spring retry\"}")));
        assertEquals(Arrays.asList("WebFetch(domain:docs.spring.io)"),
                ChatRunner.allowRules("WebFetch", m.readTree("{\"url\":\"https://Docs.Spring.io/x?a=1\"}")));
        assertTrue(ChatRunner.allowRules("WebFetch", m.readTree("{\"url\":\"file:///etc/passwd\"}")).isEmpty(), "http(s)만");
        for (String ok : Arrays.asList("WebSearch", "WebFetch(domain:docs.spring.io)", "WebFetch(domain:a-b.co.kr)")) {
            assertTrue(ChatRunner.isAllowRule(ok), ok);
        }
        for (String bad : Arrays.asList("WebFetch", "WebFetch(domain:*)", "WebFetch(domain:a.com),Bash(rm x)", "WebFetch(domain:localhost)",
                "WebFetch(domain:-a.com)", "WebSearch(x)")) {
            assertFalse(ChatRunner.isAllowRule(bad), bad);
        }
    }

    @Test
    void 읽기_단계도_조사에_필요한_도구는_연다() {
        String allowed = new ChatRunner(new KitEnv(tmp, "unused")).tools("read")[0];
        for (String r : Arrays.asList("Agent", "Bash(git blame *)", "Bash(git grep *)", "Bash(python ~/.claude/skills/*)",
                "Bash(bash ~/.claude/skills/*)")) {
            assertTrue(Arrays.asList(allowed.split(",")).contains(r), r + " 없음: " + allowed);
        }
        assertFalse(allowed.contains("Bash(git branch*)") || allowed.contains("Bash(cat"), "브랜치 삭제·비밀값 읽기 우회는 열지 않는다");
        assertTrue(ChatRunner.allowRules("Bash", JSON.createObjectNode().put("command", "git blame a.java")).isEmpty(), "이미 열린 명령은 허용 버튼을 만들지 않는다");
    }

    @Test
    void 권한_단계별_명령() {
        List<String> read = AgentEvents.command("codex", "codex", "read", null);
        assertEquals(Arrays.asList("codex", "exec", "--json", "--skip-git-repo-check", "-c", "sandbox_mode=read-only", "-c", "approval_policy=never", "-"), read);
        List<String> resume = AgentEvents.command("codex", "codex", "edit", "01a2c4bc-39ed-78b3-845d-3b8ae6ef0a86");
        assertEquals("resume", resume.get(2));
        assertTrue(resume.contains("sandbox_mode=workspace-write"));
        assertEquals("01a2c4bc-39ed-78b3-845d-3b8ae6ef0a86", resume.get(resume.size() - 2), "세션 id 다음에 - (표준 입력)");
        assertFalse(AgentEvents.command("codex", "codex", "read", "; rm -rf").contains("resume"), "이상한 세션 id는 쓰지 않는다");

        List<String> plan = AgentEvents.command("gemini", "gemini", "read", null);
        assertEquals(Arrays.asList("gemini", "-o", "stream-json", "--approval-mode", "plan", "-p", AgentEvents.GEMINI_TAIL), plan);
        List<String> test = AgentEvents.command("gemini", "gemini", "test", "556e542a-0915-4028-a6e8-47a819c6a056");
        assertTrue(test.contains("auto_edit") && test.contains("--resume") && test.contains("--allowed-tools"));
        assertFalse(AgentEvents.command("gemini", "gemini", "edit", null).contains("--allowed-tools"), "edit는 명령 실행을 허용하지 않는다");
        assertFalse(AgentEvents.command("gemini", "gemini", "edit", null).contains("yolo"));
    }

    /** 실제 프로세스로: 가짜 codex가 녹화한 출력을 내면 대화 로그·세션 id가 화면 형식으로 쌓인다 */
    @Test
    void 가짜_codex_프로세스로_보내고_받기() throws Exception {
        Path out = tmp.resolve("codex-ok.jsonl");
        Files.write(out, resource("codex-ok.jsonl").getBytes(StandardCharsets.UTF_8));
        Path stdin = tmp.resolve("stdin.txt");
        Path exe;
        if (System.getProperty("os.name").toLowerCase().contains("win")) {
            exe = tmp.resolve("fake-codex.cmd");
            Files.write(exe, ("@echo off\r\nmore > \"" + stdin + "\"\r\ntype \"" + out + "\"\r\necho warning on stderr 1>&2\r\n").getBytes(StandardCharsets.UTF_8));
        } else {
            exe = tmp.resolve("fake-codex");
            Files.write(exe, ("#!/bin/sh\ncat > '" + stdin + "'\ncat '" + out + "'\necho 'warning on stderr' >&2\n").getBytes(StandardCharsets.UTF_8));
            exe.toFile().setExecutable(true);
        }
        ChatRunner.EXE_OVERRIDE.put("codex", exe.toString());
        KitEnv env = new KitEnv(tmp.resolve("home"), "unused");
        String id = new ChatRunner(env).sendWith("codex", tmp.toString(), "README 첫 줄\n알려줘", null, "read");
        Map<String, Object> r = null;
        for (int i = 0; i < 200; i++) {
            r = ChatRunner.poll(id, 0);
            if (Boolean.TRUE.equals(r.get("done"))) {
                break;
            }
            Thread.sleep(50);
        }
        assertEquals(Boolean.TRUE, r.get("done"));
        assertEquals("01a2c4bc-39ed-78b3-845d-3b8ae6ef0a86", r.get("sessionId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ev = (List<Map<String, Object>>) r.get("events");
        assertEquals(Arrays.asList("start", "text", "tool", "text", "result"), kinds(ev), String.valueOf(ev));
        assertTrue(((String) ev.get(0).get("text")).startsWith("Codex · 권한: 읽기만"));
        assertTrue(new String(Files.readAllBytes(stdin), StandardCharsets.UTF_8).contains("README"), "지시는 표준 입력으로 (Windows more는 한글을 바꿔 써서 영문만 본다)");
        assertNull(ev.stream().filter(e -> String.valueOf(e.get("text")).contains("warning on stderr")).findFirst().orElse(null),
                "결과를 받았으면 stderr 경고는 로그에 넣지 않는다");
    }

    /** Windows의 codex·gemini는 cmd.exe가 node를 띄운다. 중단하면 그 자식까지 꺼져야 AI가 더 일하지 않는다 */
    @Test
    void 중단하면_자식_프로세스까지_끈다() throws Exception {
        Path marker = tmp.resolve("still-alive.txt");
        Path exe;
        if (System.getProperty("os.name").toLowerCase().contains("win")) {
            exe = tmp.resolve("fake-codex.cmd");
            Files.write(exe, ("@echo off\r\ncmd /c \"ping -n 4 127.0.0.1 >nul & echo x > \"" + marker + "\"\"\r\n").getBytes(StandardCharsets.UTF_8));
        } else {
            exe = tmp.resolve("fake-codex");
            Files.write(exe, ("#!/bin/sh\nsh -c 'sleep 3; touch \"" + marker + "\"'\n").getBytes(StandardCharsets.UTF_8));
            exe.toFile().setExecutable(true);
        }
        ChatRunner.EXE_OVERRIDE.put("codex", exe.toString());
        String id = new ChatRunner(new KitEnv(tmp.resolve("home"), "unused")).sendWith("codex", tmp.toString(), "hello", null, "read");
        Thread.sleep(800);
        assertTrue(ChatRunner.stop(id));
        Thread.sleep(5000);
        assertFalse(Files.exists(marker), "중단한 뒤에도 자식 프로세스가 돌아 파일을 만들었다");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ev = (List<Map<String, Object>>) ChatRunner.poll(id, 0).get("events");
        assertEquals(Arrays.asList("start", "error"), kinds(ev), "멈췄어요 한 줄만: " + ev);
    }
}
