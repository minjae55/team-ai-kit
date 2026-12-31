"""eval이 부르는 CLI(claude, codex, kit)의 실행 파일 경로.

Windows에서 npm이 까는 claude.cmd·codex.cmd는 cmd.exe를 거쳐 여러 줄 인자가 첫 줄에서 잘리고,
확장자 없는 ~/.kit/bin/kit(bash)은 바로 실행할 수 없다. 그래서 Windows에서는 진짜 .exe나 kit.cmd를 쓴다.
"""
import glob
import os
import shutil

NPM_EXE = {
    "claude": ["@anthropic-ai/claude-code/bin/claude.exe"],
    "codex": ["@openai/codex/node_modules/@openai/codex-win32-*/vendor/*/bin/codex.exe"],
}


def cli(name, env_var):
    if os.environ.get(env_var):
        return os.environ[env_var]
    if os.name != "nt":
        return name
    shim = shutil.which(name + ".cmd")
    if shim:
        for pattern in NPM_EXE.get(name, []):
            found = sorted(glob.glob(os.path.join(os.path.dirname(shim), "node_modules", pattern)))
            if found:
                return found[0]
    return shutil.which(name + ".exe") or shim or name


def kit():
    path = os.path.expanduser("~/.kit/bin/kit")
    if os.name == "nt" and os.path.exists(path + ".cmd"):
        return path + ".cmd"
    return path
