package kit.ui;

import kit.core.KitEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 대화 동안 Claude 프로세스를 이어 쓰는지: 가짜 claude(파이썬)가 한 프로세스에서 메시지를 여러 번 받는다 */
class ChatRunnerLiveTest {

    @TempDir Path tmp;

    @AfterEach
    void cleanUp() {
        ChatRunner.useClaudeForTest(null);
        ChatRunner.idleMs = 10 * 60_000L;
        ChatRunner.reapIdle(Long.MAX_VALUE);
    }

    static final String FAKE = String.join("\n",
            "import json, sys",
            "log = sys.argv[1]",
            "open(log, 'a', encoding='utf-8').write('START ' + ' '.join(sys.argv[2:]) + '\\n')",
            "for line in sys.stdin:",
            "    try:",
            "        d = json.loads(line)",
            "    except Exception:",
            "        continue",
            "    if d.get('type') != 'user':",
            "        continue",
            "    text = d['message']['content']",
            "    open(log, 'a', encoding='utf-8').write('MSG ' + text + '\\n')",
            "    sid = '11111111-2222-3333-4444-555555555555'",
            "    if text == 'web':",
            "        got = []",
            "        for i, url in enumerate(('https://docs.spring.io/a', 'https://docs.spring.io/b', 'https://evil.example.com/x')):",
            "            print(json.dumps({'type': 'control_request', 'request_id': 'r%d' % i, 'request': {'subtype': 'can_use_tool',",
            "                  'tool_name': 'WebFetch', 'input': {'url': url, 'prompt': 'p'}}}), flush=True)",
            "            for l in sys.stdin:",
            "                c = json.loads(l)",
            "                if c.get('type') == 'control_response':",
            "                    got.append(c['response']['response'].get('behavior'))",
            "                    break",
            "        text = ','.join(got)",
            "    for o in ({'type': 'system', 'subtype': 'init', 'session_id': sid},",
            "              {'type': 'assistant', 'message': {'content': [{'type': 'text', 'text': '답: ' + text}]}},",
            "              {'type': 'result', 'subtype': 'success', 'is_error': False, 'result': '답: ' + text, 'session_id': sid}):",
            "        print(json.dumps(o, ensure_ascii=False), flush=True)",
            "");

    private Path fake(Path log) throws Exception {
        String py = null;
        for (String c : new String[]{"python3", "python"}) {
            try {
                Process p = new ProcessBuilder(c, "-c", "import sys; sys.exit(sys.version_info[0] != 3)").redirectErrorStream(true).start();
                if (p.waitFor() == 0) {
                    py = c;
                    break;
                }
            } catch (java.io.IOException ignored) {
                // 없음
            }
        }
        Assumptions.assumeTrue(py != null, "Python 3 이 없으면 건너뛴다");
        Path script = tmp.resolve("fake_claude.py");
        Files.write(script, FAKE.getBytes(StandardCharsets.UTF_8));
        boolean win = System.getProperty("os.name").toLowerCase().contains("win");
        Path exe = tmp.resolve(win ? "fake-claude.cmd" : "fake-claude.sh");
        Files.write(exe, (win ? "@" + py + " -X utf8 \"" + script + "\" \"" + log + "\" %*\r\n"
                : "#!/bin/sh\nexec " + py + " \"" + script + "\" \"" + log + "\" \"$@\"\n").getBytes(StandardCharsets.UTF_8));
        exe.toFile().setExecutable(true);
        return exe;
    }

    private static Map<String, Object> await(String id) throws InterruptedException {
        Map<String, Object> r = ChatRunner.poll(id, 0);
        for (int i = 0; i < 400 && !Boolean.TRUE.equals(r.get("done")); i++) {
            Thread.sleep(25);
            r = ChatRunner.poll(id, 0);
        }
        assertEquals(true, r.get("done"), String.valueOf(r));
        return r;
    }

    private static long starts(Path log) throws Exception {
        return Files.readAllLines(log, StandardCharsets.UTF_8).stream().filter(l -> l.startsWith("START")).count();
    }

    @Test
    void 같은_대화의_다음_메시지는_떠_있는_프로세스로_보내고_조건이_바뀌면_새로_띄운다() throws Exception {
        Path log = tmp.resolve("log.txt");
        ChatRunner.useClaudeForTest(fake(log).toString());
        Path proj = Files.createDirectories(tmp.resolve("proj"));
        ChatRunner c = new ChatRunner(new KitEnv(tmp.resolve("home"), "unused"));

        Map<String, Object> r1 = await(c.send(proj.toString(), "하나", null, "read"));
        String sid = (String) r1.get("sessionId");
        assertEquals("11111111-2222-3333-4444-555555555555", sid);
        assertTrue(r1.get("events").toString().contains("답: 하나"), r1.toString());

        Map<String, Object> r2 = await(c.send(proj.toString(), "둘", sid, "read"));
        assertTrue(r2.get("events").toString().contains("답: 둘"), r2.toString());
        assertFalse(r2.get("events").toString().contains("답: 하나"), "앞 메시지의 진행 과정은 섞이지 않는다");
        assertEquals(1, starts(log), "같은 조건이면 프로세스를 새로 띄우지 않는다");

        Map<String, Object> r3 = await(c.send(proj.toString(), "셋", sid, "edit"));
        assertTrue(r3.get("events").toString().contains("답: 셋"), r3.toString());
        List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
        assertEquals(2, starts(log), "권한 단계가 바뀌면 새 권한 파일로 다시 띄운다");
        String second = lines.stream().filter(l -> l.startsWith("START")).skip(1).findFirst().orElse("");
        assertTrue(second.contains("--resume " + sid), "새로 띄워도 대화는 잇는다: " + second);

        Map<String, Object> r4 = await(c.send(proj.toString(), "넷", sid, "edit", java.util.Collections.singletonList("Bash(npm run lint)")));
        assertTrue(r4.get("events").toString().contains("답: 넷"));
        assertEquals(3, starts(log), "권한 파일에 없는 허용 규칙이 생기면 다시 띄운다");

        assertFalse(ChatRunner.LIVE.isEmpty());
        ChatRunner.idleMs = 0;
        ChatRunner.reapIdle(System.currentTimeMillis() + 1);
        assertTrue(ChatRunner.LIVE.isEmpty(), "오래 쉰 프로세스는 끈다");
        Map<String, Object> r5 = await(c.send(proj.toString(), "다섯", sid, "edit", java.util.Collections.singletonList("Bash(npm run lint)")));
        assertTrue(r5.get("events").toString().contains("답: 다섯"));
        assertEquals(4, starts(log), "끈 뒤에는 새로 띄워 --resume으로 잇는다");
    }

    @Test
    void 웹_페이지_읽기는_막지_않고_묻고_항상_허용하면_같은_사이트만_다시_묻지_않는다() throws Exception {
        Path log = tmp.resolve("log.txt");
        ChatRunner.useClaudeForTest(fake(log).toString());
        Path proj = Files.createDirectories(tmp.resolve("proj"));
        ChatRunner c = new ChatRunner(new KitEnv(tmp.resolve("home"), "unused"));
        assertFalse(c.tools("test")[1].contains("WebFetch") || c.tools("test")[1].contains("WebSearch"), "웹 도구는 막는 목록에 없다");

        String id = c.send(proj.toString(), "web", null, "read", null, null, true);
        Map<String, Object> perm = waitPerm(id, "r0");
        assertEquals("웹 페이지 읽기: https://docs.spring.io/a", perm.get("text"));
        assertEquals("docs.spring.io 사이트 읽기", perm.get("always"));
        assertEquals(java.util.Collections.singletonList("WebFetch(domain:docs.spring.io)"), ChatRunner.answer(id, "r0", "always"));
        Map<String, Object> other = waitPerm(id, "r2");   // r1(같은 사이트)은 묻지 않고 넘어가야 r2가 온다
        assertEquals("evil.example.com 사이트 읽기", other.get("always"));
        ChatRunner.answer(id, "r2", "deny");
        Map<String, Object> r = await(id);
        assertTrue(r.get("events").toString().contains("답: allow,allow,deny"), r.toString());
        assertTrue(r.get("events").toString().contains("자동 허용: 웹 페이지 읽기: https://docs.spring.io/b"), r.toString());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> waitPerm(String id, String req) throws InterruptedException {
        for (int i = 0; i < 400; i++) {
            for (Map<String, Object> e : (List<Map<String, Object>>) ChatRunner.poll(id, 0).get("events")) {
                if ("perm".equals(e.get("kind")) && req.equals(e.get("req"))) {
                    return e;
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("권한 질문이 오지 않음: " + ChatRunner.poll(id, 0));
    }
}
