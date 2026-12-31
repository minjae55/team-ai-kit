package kit.ui;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Codex·Gemini CLI를 사람 없이 실행하는 명령과, 그 JSON 출력을 화면 로그(text·tool·denied·error·result)로 바꾸는 규칙.
 * 형식은 codex-cli 0.174 `exec --json`, gemini 0.74 `-o stream-json`의 실제 출력 기준이다.
 */
final class AgentEvents {

    private AgentEvents() {}

    static final List<String> TOOLS = Arrays.asList("claude", "codex", "gemini");

    static String name(String tool) {
        return "codex".equals(tool) ? "Codex" : "gemini".equals(tool) ? "Gemini CLI" : "Claude Code";
    }

    /** gemini -p 는 표준 입력 뒤에 붙는다. 지시는 표준 입력으로 넘기고 이 한 줄만 인자로 준다 (Windows cmd.exe가 여러 줄 인자를 자르므로) */
    static final String GEMINI_TAIL = "위 지시대로 진행하세요.";

    /**
     * 권한 단계별 실행 명령. 지시는 표준 입력으로 넘긴다.
     * codex: read=read-only 샌드박스, edit·test=workspace-write(작업 폴더만 쓰기, 네트워크 막힘). 승인은 묻지 않음(never)
     * gemini: read=plan(읽기만), edit=auto_edit(파일 수정만 자동 허용), test=auto_edit + 빌드·테스트 명령만 허용, all=yolo
     * codex all: 샌드박스 없이 (danger-full-access). 사람이 "모두 허용"을 고른 때만
     * -c 값은 따옴표 없이 쓴다: TOML로 못 읽으면 문자열로 쓰는 codex 규칙을 이용해 Windows 따옴표 처리를 피한다
     */
    static List<String> command(String tool, String exe, String mode, String sessionId) {
        return command(tool, exe, mode, sessionId, null);
    }

    /** model: 비우면 각 도구의 기본 모델 */
    static List<String> command(String tool, String exe, String mode, String sessionId, String model) {
        boolean m = model != null && !model.isEmpty();
        List<String> cmd = new ArrayList<String>();
        cmd.add(exe);
        if ("codex".equals(tool)) {
            cmd.add("exec");
            boolean resume = sessionId != null && sessionId.matches("[0-9a-fA-F-]{8,64}");
            if (resume) {
                cmd.add("resume");
            }
            cmd.addAll(Arrays.asList("--json", "--skip-git-repo-check",
                    "-c", "sandbox_mode=" + ("read".equals(mode) ? "read-only" : "all".equals(mode) ? "danger-full-access" : "workspace-write"),
                    "-c", "approval_policy=never"));
            if (m) {
                cmd.addAll(Arrays.asList("-c", "model=" + model));
            }
            if (resume) {
                cmd.add(sessionId);
            }
            cmd.add("-");
        } else if ("gemini".equals(tool)) {
            cmd.addAll(Arrays.asList("-o", "stream-json", "--approval-mode", "read".equals(mode) ? "plan" : "all".equals(mode) ? "yolo" : "auto_edit"));
            if (m) {
                cmd.addAll(Arrays.asList("-m", model));
            }
            if (sessionId != null && sessionId.matches("[0-9a-fA-F-]{8,64}")) {
                cmd.add("--resume");
                cmd.add(sessionId);
            }
            if ("test".equals(mode)) {
                cmd.add("--allowed-tools");
                cmd.add("run_shell_command(./gradlew),run_shell_command(gradle),run_shell_command(mvn),run_shell_command(./mvnw),"
                        + "run_shell_command(npm test),run_shell_command(npm run),run_shell_command(pnpm test),run_shell_command(yarn test)");
            }
            cmd.add("-p");
            cmd.add(GEMINI_TAIL);
        } else {
            throw new IllegalArgumentException("모르는 AI 도구예요: " + tool);
        }
        return cmd;
    }

    /** 줄 하나를 읽은 결과 */
    static final class Parser {
        final String tool;
        String sessionId;
        boolean gotResult;
        private final StringBuilder pending = new StringBuilder();   // gemini 답은 조각(delta)으로 온다
        private final List<String> denials = new ArrayList<String>();

        Parser(String tool) {
            this.tool = tool;
        }

        List<Map<String, Object>> line(JsonNode d) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            if ("codex".equals(tool)) {
                codex(d, out);
            } else {
                gemini(d, out);
            }
            return out;
        }

        /** 출력이 끝났을 때 남은 조각 */
        List<Map<String, Object>> end() {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            flush(out);
            return out;
        }

        private void codex(JsonNode d, List<Map<String, Object>> out) {
            String type = d.path("type").asText();
            JsonNode item = d.path("item");
            switch (type) {
                case "thread.started":
                    sessionId = d.path("thread_id").asText(null);
                    break;
                case "item.started":
                    if ("command_execution".equals(item.path("type").asText())) {
                        out.add(event("tool", "명령 실행: " + shortCommand(item.path("command").asText())));
                    }
                    break;
                case "item.completed":
                    switch (item.path("type").asText()) {
                        case "agent_message":
                            if (!item.path("text").asText().trim().isEmpty()) {
                                out.add(event("text", item.path("text").asText()));
                            }
                            break;
                        case "command_execution":
                            int code = item.path("exit_code").asInt(0);
                            if (code != 0) {
                                String o = item.path("aggregated_output").asText().trim();
                                out.add(event("tool", "명령 실패(코드 " + code + ")" + (o.isEmpty() ? "" : ": " + cut(o, 200))));
                            }
                            break;
                        case "file_change":
                            List<String> paths = new ArrayList<String>();
                            for (JsonNode c : item.path("changes")) {
                                paths.add(c.path("path").asText());
                            }
                            boolean failed = "failed".equals(item.path("status").asText());
                            out.add(event(failed ? "denied" : "tool", (failed ? "파일 수정 막힘: " : "파일 수정: ") + String.join(", ", paths)));
                            if (failed) {
                                denials.add("파일 수정: " + String.join(", ", paths));
                            }
                            break;
                        case "mcp_tool_call":
                            out.add(event("tool", "도구: " + item.path("server").asText() + "/" + item.path("tool").asText()));
                            break;
                        case "web_search":
                            out.add(event("tool", "웹 검색: " + item.path("query").asText()));
                            break;
                        case "error":
                            out.add(event("info", item.path("message").asText()));   // 경고 수준 (실패는 turn.failed로 온다)
                            break;
                        default:
                            break;
                    }
                    break;
                case "turn.completed":
                    out.add(result(true, "", d.path("usage").path("input_tokens").asLong(0) + d.path("usage").path("output_tokens").asLong(0)));
                    break;
                case "turn.failed":
                    out.add(event("error", d.path("error").path("message").asText("Codex가 실패했어요")));
                    out.add(result(false, d.path("error").path("message").asText(""), 0));
                    break;
                default:
                    break;
            }
        }

        private void gemini(JsonNode d, List<Map<String, Object>> out) {
            String type = d.path("type").asText();
            if ("message".equals(type) && "assistant".equals(d.path("role").asText())) {
                pending.append(d.path("content").asText());
                return;
            }
            flush(out);
            switch (type) {
                case "init":
                    sessionId = d.path("session_id").asText(null);
                    break;
                case "tool_use":
                    out.add(event("tool", describeGemini(d.path("tool_name").asText(), d.path("parameters"))));
                    break;
                case "tool_result":
                    if (!"success".equals(d.path("status").asText())) {
                        String msg = d.path("error").path("message").asText(d.path("output").asText("도구 실행 실패"));
                        boolean denied = DENIED.matcher(msg).find();
                        out.add(event(denied ? "denied" : "tool", (denied ? "권한이 없어 막았어요: " : "도구 실패: ") + cut(msg, 300)));
                        if (denied) {
                            denials.add(cut(msg, 120));
                        }
                    }
                    break;
                case "error":
                    out.add(event("error", d.path("message").asText(d.toString())));
                    break;
                case "result":
                    boolean ok = "success".equals(d.path("status").asText());
                    if (!ok) {
                        out.add(event("error", d.path("error").path("message").asText("Gemini가 실패했어요")));
                    }
                    out.add(result(ok, "", d.path("stats").path("total_tokens").asLong(0)));
                    break;
                default:
                    break;
            }
        }

        private void flush(List<Map<String, Object>> out) {
            if (pending.toString().trim().length() > 0) {
                out.add(event("text", pending.toString().trim()));
            }
            pending.setLength(0);
        }

        private Map<String, Object> result(boolean ok, String text, long tokens) {
            gotResult = true;
            Map<String, Object> e = event("result", text);
            e.put("ok", ok);
            e.put("turns", 1);
            e.put("tokens", tokens);
            e.put("denials", new ArrayList<String>(denials));
            return e;
        }
    }

    private static final Pattern DENIED = Pattern.compile("(?i)approv|not allowed|denied|permission|plan mode|rejected|policy");

    /** Windows codex는 명령을 powershell.exe -Command '...'(또는 "...")로 감싼다. 안쪽만 보여 준다 */
    static String shortCommand(String c) {
        Matcher m = Pattern.compile("powershell(?:\\.exe)?\"?\\s+-Command\\s+(['\"])(.*)\\1\\s*$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(c);
        return cut(m.find() ? m.group(2) : c, 160);
    }

    static String describeGemini(String name, JsonNode p) {
        switch (name) {
            case "read_file":
            case "read_many_files":
                return "파일 읽음: " + p.path("file_path").asText(p.path("paths").toString());
            case "write_file":
            case "replace":
                return "파일 수정: " + p.path("file_path").asText();
            case "run_shell_command":
                return "명령 실행: " + cut(p.path("command").asText(), 160);
            case "glob":
                return "파일 찾기: " + p.path("pattern").asText();
            case "search_file_content":
            case "grep":
                return "검색: " + p.path("pattern").asText();
            case "list_directory":
                return "폴더 보기: " + p.path("dir_path").asText(p.path("path").asText());
            default:
                return ChatRunner.describe(name, p);
        }
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    static Map<String, Object> event(String kind, String text) {
        Map<String, Object> e = new LinkedHashMap<String, Object>();
        e.put("kind", kind);
        e.put("text", text);
        return e;
    }
}
