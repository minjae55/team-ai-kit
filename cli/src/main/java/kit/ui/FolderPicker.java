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

    /*
     * Windows PowerShell 5.1의 FolderBrowserDialog는 트리만 있는 옛날 창이라, 탐색기와 같은 최신 창(IFileOpenDialog의 폴더 고르기 모드)을 COM으로 띄운다.
     * 컴파일·COM이 실패하면 예전 창으로 돌아간다. 취소하면 아무것도 출력하지 않는다
     */
    static final String WINDOWS_SCRIPT = String.join("\n",
            "[Console]::OutputEncoding=[Text.Encoding]::UTF8",
            "Add-Type -AssemblyName System.Windows.Forms",
            "$src = @'",
            "using System;",
            "using System.Runtime.InteropServices;",
            "public static class KitFolderDialog {",
            "  [ComImport, Guid(\"DC1C5A9C-E88A-4dde-A5A1-60F82A20AEF7\")] class FileOpenDialogRCW {}",
            "  [ComImport, Guid(\"42f85136-db7e-439c-85f1-e4075d135fc8\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]",
            "  interface IFileDialog {",
            "    [PreserveSig] int Show(IntPtr parent);",
            "    void SetFileTypes(uint n, IntPtr specs); void SetFileTypeIndex(uint i); void GetFileTypeIndex(out uint i);",
            "    void Advise(IntPtr sink, out uint cookie); void Unadvise(uint cookie);",
            "    void SetOptions(uint fos); void GetOptions(out uint fos);",
            "    void SetDefaultFolder(IShellItem si); void SetFolder(IShellItem si); void GetFolder(out IShellItem si); void GetCurrentSelection(out IShellItem si);",
            "    void SetFileName([MarshalAs(UnmanagedType.LPWStr)] string s); void GetFileName([MarshalAs(UnmanagedType.LPWStr)] out string s);",
            "    void SetTitle([MarshalAs(UnmanagedType.LPWStr)] string s); void SetOkButtonLabel([MarshalAs(UnmanagedType.LPWStr)] string s);",
            "    void SetFileNameLabel([MarshalAs(UnmanagedType.LPWStr)] string s); void GetResult(out IShellItem si);",
            "  }",
            "  [ComImport, Guid(\"43826D1E-E718-42EE-BC55-A1E261C37BFE\"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]",
            "  interface IShellItem {",
            "    void BindToHandler(IntPtr pbc, ref Guid bhid, ref Guid riid, out IntPtr ppv); void GetParent(out IShellItem si);",
            "    void GetDisplayName(uint sigdn, [MarshalAs(UnmanagedType.LPWStr)] out string name);",
            "  }",
            "  public static string Pick(IntPtr owner, string title) {",
            "    IFileDialog d = (IFileDialog)new FileOpenDialogRCW();",
            "    uint o; d.GetOptions(out o); d.SetOptions(o | 0x20 | 0x40);",   // FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM
            "    d.SetTitle(title); d.SetOkButtonLabel(\"폴더 선택\"); d.SetFileNameLabel(\"폴더:\");",
            "    int hr = d.Show(owner);",
            "    if (hr == unchecked((int)0x800704C7)) return null;",          // 취소
            "    if (hr != 0) Marshal.ThrowExceptionForHR(hr);",
            "    IShellItem it; d.GetResult(out it); string s; it.GetDisplayName(0x80058000, out s); return s;",   // SIGDN_FILESYSPATH
            "  }",
            "}",
            "'@",
            // 보이지 않는 맨 앞 창을 주인으로 띄워야 폴더 창이 브라우저 뒤에 숨지 않는다
            "$f = New-Object System.Windows.Forms.Form -Property @{TopMost=$true;ShowInTaskbar=$false;Width=1;Height=1;Opacity=0;StartPosition='CenterScreen'}",
            "$f.Show(); $f.Activate()",
            "$p = $null",
            "try { Add-Type -TypeDefinition $src -ErrorAction Stop; $p = [KitFolderDialog]::Pick($f.Handle, '프로젝트 폴더를 고르세요') }",
            "catch { $d = New-Object System.Windows.Forms.FolderBrowserDialog; $d.Description = '프로젝트 폴더를 고르세요'; if ($d.ShowDialog($f) -eq 'OK') { $p = $d.SelectedPath } }",
            "$f.Close()",
            "if ($p) { $p }");

    /** 고른 경로. 취소하면 null. 창을 띄울 수 없으면 IOException */
    public static String pick() throws IOException, InterruptedException {
        String os = System.getProperty("os.name", "").toLowerCase();
        List<String> cmd;
        if (os.contains("mac")) {
            cmd = Arrays.asList("osascript",
                    "-e", "tell application \"System Events\" to activate",
                    "-e", "tell application \"System Events\" to return POSIX path of (choose folder with prompt \"프로젝트 폴더를 고르세요\")");
        } else if (os.contains("win")) {
            // 따옴표·줄바꿈이 섞인 스크립트를 명령줄로 안전하게 넘기려고 EncodedCommand(UTF-16LE base64)로 보낸다
            String encoded = java.util.Base64.getEncoder().encodeToString(WINDOWS_SCRIPT.getBytes(StandardCharsets.UTF_16LE));
            cmd = Arrays.asList(kit.core.WindowsShortcut.powershell(), "-NoProfile", "-STA", "-EncodedCommand", encoded);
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
        for (String dir : kit.core.WindowsShortcut.pathEnv().split(java.io.File.pathSeparator)) {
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
