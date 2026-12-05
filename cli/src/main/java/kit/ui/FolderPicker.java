package kit.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 운영체제의 폴더 고르기 창을 띄워 고른 폴더의 전체 경로를 돌려준다.
 * 브라우저는 보안상 전체 경로를 알려 주지 않아서, 내 PC에서 도는 화면 서버가 대신 창을 띄운다.
 */
public final class FolderPicker {

    private FolderPicker() {}

    /** 고른 경로. 취소하면 null. 창을 띄울 수 없으면 IOException */
    public static String pick() throws IOException, InterruptedException {
        String os = System.getProperty("os.name", "").toLowerCase();
        List<String> cmd;
        if (os.contains("mac")) {
            cmd = Arrays.asList("osascript",
                    "-e", "tell application \"System Events\" to activate",
                    "-e", "tell application \"System Events\" to return POSIX path of (choose folder with prompt \"프로젝트 폴더를 고르세요\")");
        } else if (os.contains("win")) {
            cmd = Arrays.asList(kit.core.WindowsShortcut.powershell(), "-NoProfile", "-STA", "-Command",
                    "[Console]::OutputEncoding=[Text.Encoding]::UTF8; Add-Type -AssemblyName System.Windows.Forms; "
                            // 보이지 않는 맨 앞 창을 주인으로 띄워야 폴더 창이 브라우저 뒤에 숨지 않는다
                            + "$f=New-Object System.Windows.Forms.Form -Property @{TopMost=$true;ShowInTaskbar=$false;Width=1;Height=1;Opacity=0;StartPosition='CenterScreen'}; "
                            + "$f.Show(); $f.Activate(); "
                            + "$d=New-Object System.Windows.Forms.FolderBrowserDialog; $d.Description='프로젝트 폴더를 고르세요'; "
                            + "$r=$d.ShowDialog($f); $f.Close(); if($r -eq 'OK'){$d.SelectedPath}");
        } else if (onPath("zenity")) {
            cmd = Arrays.asList("zenity", "--file-selection", "--directory", "--title=프로젝트 폴더를 고르세요");
        } else if (onPath("kdialog")) {
            cmd = Arrays.asList("kdialog", "--getexistingdirectory", System.getProperty("user.home"));
        } else {
            throw new IOException("폴더 고르기 창을 띄울 수 없어요 (zenity 또는 kdialog 필요). 경로를 직접 입력하세요");
        }
        Process p = new ProcessBuilder(cmd).start();
        p.getOutputStream().close();   // PowerShell은 입력이 열려 있으면 끝나지 않고 기다린다
        java.util.concurrent.Future<String> err = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }).submit(() -> read(p.getErrorStream()));
        String out = read(p.getInputStream()).trim();
        if (!p.waitFor(10, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            return null;
        }
        String errText;
        try {
            errText = err.get(5, TimeUnit.SECONDS).trim();
        } catch (Exception e) {
            errText = "";
        }
        // 취소는 조용히(macOS는 -128 "User canceled"), 그 밖의 실패는 이유를 알려 준다
        if (p.exitValue() != 0 && !errText.isEmpty() && !errText.contains("-128") && !errText.toLowerCase().contains("cancel")) {
            throw new IOException("폴더 고르기 창을 띄우지 못했어요: " + (errText.length() > 300 ? errText.substring(0, 300) + "…" : errText)
                    + " (경로를 직접 입력해도 돼요)");
        }
        if (p.exitValue() != 0 || out.isEmpty()) {
            return null;   // 취소
        }
        String path = out.split("\\R")[0];
        if (path.length() > 1 && (path.endsWith("/") || path.endsWith("\\"))) {
            path = path.substring(0, path.length() - 1);
        }
        return Files.isDirectory(Paths.get(path)) ? path : null;
    }

    private static boolean onPath(String exe) {
        for (String dir : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
            if (Files.isExecutable(Paths.get(dir, exe))) {
                return true;
            }
        }
        return false;
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) {
            buf.write(b, 0, n);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }
}
