package kit.ui;

import kit.core.AlertWatch;
import kit.core.KitEnv;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 빠른 실행: 새 터미널 창을 열고, 고른 프로젝트 폴더에서 AI 에이전트(대화형)를 요청과 함께 시작한다.
 * 권한 확인은 평소처럼 터미널에서 사람이 한다. 요청 문장은 파일로 넘겨 셸 명령으로 해석되지 않게 한다.
 */
public final class AgentLauncher {

    /** 지원하는 터미널 AI 도구: id, 화면 이름, 실행 파일, 요청 앞에 붙는 인자 (대화형으로 시작) */
    static final String[][] TOOLS = {
            {"claude", "Claude Code", "claude", ""},
            {"codex", "Codex", "codex", ""},
            {"gemini", "Gemini CLI", "gemini", "-i"},
    };

    private final KitEnv env;

    public AgentLauncher(KitEnv env) {
        this.env = env;
    }

    /** 이 PC에서 실행할 수 있는 도구 목록 */
    public List<Map<String, Object>> available() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        String path = AlertWatch.withToolPaths(System.getenv("PATH"), env.home());
        for (String[] t : TOOLS) {
            String exe = AlertWatch.resolveExecutable(t[2], path);
            if (!new File(exe).isAbsolute() || !new File(exe).canExecute()) {
                exe = windowsExe(t[2], path);
            }
            if (exe == null || !new File(exe).isAbsolute()) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", t[0]);
            m.put("name", t[1]);
            out.add(m);
        }
        return out;
    }

    /** Windows: PATH에서 claude.cmd / claude.exe 같은 실행 파일을 찾는다 */
    private static String windowsExe(String name, String path) {
        if (!isWindows()) {
            return null;
        }
        for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            for (String ext : new String[]{".cmd", ".exe", ".bat", ".ps1"}) {
                File f = new File(dir, name + ext);
                if (f.isFile()) {
                    return f.getAbsolutePath();
                }
            }
        }
        return null;
    }

    /** 준비 결과: 실행할 명령, 만든 스크립트, 사람이 직접 붙여 넣을 수 있는 명령 */
    public static final class Plan {
        public List<String> command;
        public Path script;
        public String manual;
    }

    /** 검사하고 스크립트를 만든다. 실행은 하지 않는다 (테스트에서도 쓴다) */
    public Plan prepare(String toolId, String dir, String prompt) throws IOException {
        String[] tool = null;
        for (String[] t : TOOLS) {
            if (t[0].equals(toolId)) {
                tool = t;
            }
        }
        if (tool == null) {
            throw new IllegalArgumentException("모르는 도구: " + toolId);
        }
        if (prompt == null || prompt.trim().isEmpty()) {
            throw new IllegalArgumentException("요청이 비어 있어요");
        }
        if (prompt.length() > 4000) {
            throw new IllegalArgumentException("요청이 너무 길어요 (4000자까지)");
        }
        Path project = Paths.get(dir == null ? "" : dir.trim()).toAbsolutePath().normalize();
        if (!Files.isDirectory(project)) {
            throw new IllegalArgumentException("프로젝트 폴더가 없어요: " + project);
        }
        String path = AlertWatch.withToolPaths(System.getenv("PATH"), env.home());
        String exe = AlertWatch.resolveExecutable(tool[2], path);
        if (!new File(exe).isAbsolute()) {
            String w = windowsExe(tool[2], path);
            exe = w == null ? tool[2] : w;
        }

        Path runDir = env.kitDir().resolve("run").resolve(new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date()));
        Files.createDirectories(runDir);
        Path promptFile = runDir.resolve("prompt.txt");
        Files.write(promptFile, prompt.trim().getBytes(StandardCharsets.UTF_8));
        Plan plan = new Plan();
        String extra = tool[3].isEmpty() ? "" : tool[3] + " ";
        if (isWindows()) {
            plan.script = runDir.resolve("run.ps1");
            String ps = "$ErrorActionPreference = 'Continue'\r\n"
                    + "Set-Location -LiteralPath " + psQuote(project.toString()) + "\r\n"
                    + "Write-Host '팀 AI 키트 빠른 실행: " + tool[1] + "' -ForegroundColor Cyan\r\n"
                    + "$p = Get-Content -Raw -Encoding UTF8 -LiteralPath " + psQuote(promptFile.toString()) + "\r\n"
                    + "& " + psQuote(exe) + " " + extra + "$p\r\n";
            // PowerShell 5는 BOM이 없으면 UTF-8 한글을 깨뜨린다
            byte[] body = ps.getBytes(StandardCharsets.UTF_8);
            byte[] withBom = new byte[body.length + 3];
            withBom[0] = (byte) 0xEF;
            withBom[1] = (byte) 0xBB;
            withBom[2] = (byte) 0xBF;
            System.arraycopy(body, 0, withBom, 3, body.length);
            Files.write(plan.script, withBom);
            plan.command = Arrays.asList("cmd", "/c", "start", "\"팀 AI 키트\"", "powershell", "-NoExit",
                    "-ExecutionPolicy", "Bypass", "-File", plan.script.toString());
            plan.manual = "cd " + project + "; " + tool[2] + " " + extra + "\"<요청>\"";
        } else {
            plan.script = runDir.resolve("run.sh");
            String sh = "#!/bin/bash\n"
                    + "cd " + shQuote(project.toString()) + " || exit 1\n"
                    + "export PATH=" + shQuote(path) + "\n"
                    + "printf '\\033[36m팀 AI 키트 빠른 실행: %s\\033[0m\\n' " + shQuote(tool[1]) + "\n"
                    + "exec " + shQuote(exe) + " " + extra + "\"$(cat " + shQuote(promptFile.toString()) + ")\"\n";
            Files.write(plan.script, sh.getBytes(StandardCharsets.UTF_8));
            plan.script.toFile().setExecutable(true);
            String scriptPath = plan.script.toString();
            if (scriptPath.contains("\"") || scriptPath.contains("'") || scriptPath.contains("\\")) {
                throw new IllegalArgumentException("홈 폴더 경로에 따옴표가 있어 터미널을 열 수 없어요");
            }
            if (isMac()) {
                plan.command = Arrays.asList("osascript",
                        "-e", "tell application \"Terminal\" to activate",
                        "-e", "tell application \"Terminal\" to do script \"bash '" + scriptPath + "'\"");
            } else {
                plan.command = Arrays.asList("x-terminal-emulator", "-e", "bash", scriptPath);
            }
            plan.manual = "bash " + shQuote(scriptPath);
        }
        return plan;
    }

    /** 터미널을 연다. 실패하면 직접 붙여 넣을 명령을 알려 준다 */
    public Map<String, Object> launch(String toolId, String dir, String prompt) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        Plan plan;
        try {
            plan = prepare(toolId, dir, prompt);
        } catch (IllegalArgumentException | IOException e) {
            res.put("code", 1);
            res.put("output", e.getMessage());
            return res;
        }
        try {
            Process p = new ProcessBuilder(plan.command).redirectErrorStream(true).start();
            if (p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() != 0) {
                throw new IOException("터미널 실행 실패 (종료 코드 " + p.exitValue() + ")");
            }
            res.put("code", 0);
            res.put("output", "터미널 창을 열었어요. 권한 확인은 터미널에서 해 주세요.");
        } catch (IOException | InterruptedException e) {
            res.put("code", 1);
            res.put("output", "터미널을 열지 못했어요 (" + e.getMessage() + "). 터미널에서 직접 실행하세요:\n" + plan.manual);
        }
        return res;
    }

    static String shQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    static String psQuote(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase().contains("mac");
    }
}
