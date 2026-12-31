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
            if (exe == null && isWindows()) {
                File local = env.home().resolve(".local").resolve("bin").resolve(t[2] + ".exe").toFile();
                exe = local.isFile() ? local.getAbsolutePath() : null;   // 설치 직후 이 화면의 PATH에 아직 없을 때
            }
            if (exe == null || !new File(exe).isAbsolute()) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", t[0]);
            m.put("name", t[1]);
            m.put("path", exe);
            out.add(m);
        }
        return out;
    }

    /** Windows: PATH에서 claude.cmd / claude.exe 같은 실행 파일을 찾는다 */
    private static String windowsExe(String name, String path) {
        if (!isWindows()) {
            return null;
        }
        List<String> dirs = new ArrayList<String>(Arrays.asList(kit.core.WindowsShortcut.pathEnv().split(File.pathSeparator)));
        // PATH에 없어도 흔한 설치 위치: npm 전역(%APPDATA%\npm), 공식 설치(%USERPROFILE%\.local\bin)
        if (System.getenv("APPDATA") != null) {
            dirs.add(new File(System.getenv("APPDATA"), "npm").getPath());
        }
        dirs.add(new File(System.getProperty("user.home"), ".local\\bin").getPath());
        for (String dir : dirs) {
            for (String ext : new String[]{".exe", ".cmd", ".bat"}) {
                File f = new File(dir, name + ext);
                if (!dir.isEmpty() && f.isFile()) {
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
            plan.command = Arrays.asList("cmd", "/c", "start", "\"팀 AI 키트\"", kit.core.WindowsShortcut.powershell(), "-NoExit",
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

    /** 공식 설치 명령 (고정값. 화면에서 받은 문자열은 명령에 넣지 않는다): id, 화면 이름, macOS·Linux, Windows */
    static final String[][] INSTALL = {
            {"claude", "Claude Code", "curl -fsSL https://claude.ai/install.sh | bash", "irm https://claude.ai/install.ps1 | iex"},
            {"codex", "Codex", "npm install -g @openai/codex", "npm install -g @openai/codex"},
            {"gemini", "Gemini CLI", "npm install -g @google/gemini-cli", "npm install -g @google/gemini-cli"},
    };

    /** AI 도구 공식 설치 명령을 새 터미널에서 실행한다. 설치·로그인은 사람이 터미널에서 지켜본다 */
    public Map<String, Object> install(String toolId) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        String[] t = null;
        for (String[] x : INSTALL) {
            if (x[0].equals(toolId)) {
                t = x;
            }
        }
        if (t == null) {
            res.put("code", 1);
            res.put("output", "모르는 도구: " + toolId);
            return res;
        }
        String cmd = isWindows() ? t[3] : t[2];
        try {
            Path runDir = env.kitDir().resolve("run").resolve("install-" + new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date()));
            Files.createDirectories(runDir);
            List<String> command;
            if (isWindows()) {
                Path script = runDir.resolve("install.ps1");
                String ps = "$ProgressPreference = 'SilentlyContinue'\r\n"   // 진행 막대가 Windows PowerShell 다운로드를 크게 늦춘다
                        + "[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12\r\n"
                        + "Write-Host '팀 AI 키트: " + t[1] + " 설치' -ForegroundColor Cyan\r\n"
                        + "Write-Host '> " + cmd.replace("'", "''") + "'\r\n"
                        + "Write-Host '받는 중이에요. 1~3분 걸릴 수 있어요...'\r\n"
                        + "try { " + cmd + " } catch { Write-Host ('설치 중 오류: ' + $_.Exception.Message) -ForegroundColor Red }\r\n"
                        + "Write-Host ''\r\n"
                        + "$found = Get-Command " + t[0] + " -ErrorAction SilentlyContinue\r\n"
                        + "if (-not $found -and (Test-Path \"$env:USERPROFILE\\.local\\bin\\" + t[0] + ".exe\")) { $found = $true }\r\n"
                        + "if ($found) { Write-Host '설치됐어요. 키트 화면에서 [다시 확인]을 누르세요. 처음 한 번은 새 터미널에서 " + t[0] + " 를 실행해 로그인하세요.' -ForegroundColor Green }\r\n"
                        + "else { Write-Host '설치를 확인하지 못했어요. 위 메시지를 확인하세요. Codex·Gemini CLI는 Node.js(npm)가 필요해요.' -ForegroundColor Yellow }\r\n";
                byte[] body = ps.getBytes(StandardCharsets.UTF_8);
                byte[] withBom = new byte[body.length + 3];
                withBom[0] = (byte) 0xEF;
                withBom[1] = (byte) 0xBB;
                withBom[2] = (byte) 0xBF;
                System.arraycopy(body, 0, withBom, 3, body.length);
                Files.write(script, withBom);
                command = Arrays.asList("cmd", "/c", "start", "\"팀 AI 키트\"", kit.core.WindowsShortcut.powershell(), "-NoExit", "-ExecutionPolicy", "Bypass", "-File", script.toString());
            } else {
                Path script = runDir.resolve("install.sh");
                String sh = "#!/bin/bash\nprintf '\\033[36m팀 AI 키트: %s 설치\\033[0m\\n> %s\\n' " + shQuote(t[1]) + " " + shQuote(cmd) + "\n"
                        + cmd + "\necho\nprintf '\\033[36m설치가 끝나면 키트 화면에서 [다시 확인]을 누르세요. 처음 한 번은 새 터미널에서 %s 를 실행해 로그인하세요.\\033[0m\\n' " + shQuote(t[0]) + "\n";
                Files.write(script, sh.getBytes(StandardCharsets.UTF_8));
                String sp = script.toString();
                if (sp.contains("\"") || sp.contains("'") || sp.contains("\\")) {
                    throw new IOException("홈 폴더 경로에 따옴표가 있어 터미널을 열 수 없어요");
                }
                command = isMac()
                        ? Arrays.asList("osascript", "-e", "tell application \"Terminal\" to activate",
                                "-e", "tell application \"Terminal\" to do script \"bash '" + sp + "'\"")
                        : Arrays.asList("x-terminal-emulator", "-e", "bash", sp);
            }
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() != 0) {
                throw new IOException("종료 코드 " + p.exitValue());
            }
            res.put("code", 0);
            res.put("output", "터미널에서 " + t[1] + " 설치를 시작했어요. 끝나면 [다시 확인]을 누르세요.");
        } catch (IOException | InterruptedException e) {
            res.put("code", 1);
            res.put("output", "터미널을 열지 못했어요 (" + e.getMessage() + "). 터미널에서 직접 실행하세요:\n" + cmd);
        }
        return res;
    }

    /** GitHub 로그인(gh auth login)을 새 터미널에서 연다. 명령은 고정값이고, 로그인은 사람이 터미널·브라우저에서 한다 */
    public Map<String, Object> githubLogin() {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        String cmd = "gh auth login --web --git-protocol https --hostname github.com";
        try {
            Path runDir = env.kitDir().resolve("run").resolve("gh-login-" + new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date()));
            Files.createDirectories(runDir);
            List<String> command;
            if (isWindows()) {
                Path script = runDir.resolve("login.ps1");
                String ps = "Write-Host '팀 AI 키트: GitHub 계정 연결' -ForegroundColor Cyan\r\n"
                        + "Write-Host '> " + cmd + "'\r\n"
                        + "try { " + cmd + " } catch { Write-Host ('오류: ' + $_.Exception.Message + ' (gh가 없으면 https://cli.github.com 에서 설치)') -ForegroundColor Red }\r\n"
                        + "Write-Host ''\r\n"
                        + "Write-Host '끝나면 키트 화면으로 돌아가세요. 자동으로 확인해요.' -ForegroundColor Green\r\n";
                byte[] body = ps.getBytes(StandardCharsets.UTF_8);
                byte[] withBom = new byte[body.length + 3];
                withBom[0] = (byte) 0xEF;
                withBom[1] = (byte) 0xBB;
                withBom[2] = (byte) 0xBF;
                System.arraycopy(body, 0, withBom, 3, body.length);
                Files.write(script, withBom);
                command = Arrays.asList("cmd", "/c", "start", "\"팀 AI 키트\"", kit.core.WindowsShortcut.powershell(), "-NoExit", "-ExecutionPolicy", "Bypass", "-File", script.toString());
            } else {
                Path script = runDir.resolve("login.sh");
                Files.write(script, ("#!/bin/bash\n" + cmd + "\necho\necho '끝나면 키트 화면으로 돌아가세요. 자동으로 확인해요.'\n").getBytes(StandardCharsets.UTF_8));
                String sp = script.toString();
                if (sp.contains("\"") || sp.contains("'") || sp.contains("\\")) {
                    throw new IOException("홈 폴더 경로에 따옴표가 있어 터미널을 열 수 없어요");
                }
                command = isMac()
                        ? Arrays.asList("osascript", "-e", "tell application \"Terminal\" to activate",
                                "-e", "tell application \"Terminal\" to do script \"bash '" + sp + "'\"")
                        : Arrays.asList("x-terminal-emulator", "-e", "bash", sp);
            }
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() != 0) {
                throw new IOException("종료 코드 " + p.exitValue());
            }
            res.put("code", 0);
            res.put("output", "터미널에서 GitHub 로그인을 마치고 이 창으로 돌아오세요");
        } catch (IOException | InterruptedException e) {
            res.put("code", 1);
            res.put("output", "터미널을 열지 못했어요 (" + e.getMessage() + "). 터미널에서 직접 실행하세요:\n" + cmd);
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
