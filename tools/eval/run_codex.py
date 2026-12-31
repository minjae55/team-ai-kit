#!/usr/bin/env python3
"""기존 읽기 전용 시나리오를 Codex CLI로 실행하고 채점한다."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile

from grade import grade
from run import ROOT, InstalledSkillOff, build_workdir
import cli_bin


def repository_state(work):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=work)

    files = {}
    for directory, dirs, names in os.walk(work):
        if Path(directory) == work and ".git" in dirs:
            dirs.remove(".git")
        for name in dirs + names:
            path = Path(directory) / name
            mode = path.lstat().st_mode
            content = None
            if stat.S_ISLNK(mode):
                content = os.readlink(path)
            elif stat.S_ISREG(mode):
                content = hashlib.sha256(path.read_bytes()).hexdigest()
            files[str(path.relative_to(work))] = (mode, content)
    return {
        "작업 파일": files,
        "스테이징": git("ls-files", "--stage", "-z"),
        "현재 커밋": git("rev-parse", "HEAD"),
        "브랜치·태그": git("for-each-ref", "--format=%(refname) %(objectname)"),
        "커밋 이동 기록": git("reflog", "--all", "--format=%H %gD %gs"),
    }


def read_trace(stdout, work, skill, skill_text):
    answer, commands = "", []
    completed = selected = False
    local = f".agents/skills/{skill}/SKILL.md"
    path = rf"(?<![\w./~-])(?:{re.escape(Path(work).as_posix())}/|\./)?{re.escape(local)}(?![\w./-])"  # Windows: C:\\… 와 C:/… 를 같게 본다
    for line in stdout.splitlines():
        try:
            event = json.loads(line)
        except json.JSONDecodeError:
            continue
        if event.get("type") == "turn.completed":
            completed = True
        if event.get("type") != "item.completed":
            continue
        item = event["item"]
        if item.get("type") == "agent_message":
            answer = item.get("text", "")
        if item.get("type") == "command_execution":
            command = item.get("command", "")
            commands.append(command)
            output = item.get("aggregated_output", "").replace("\r\n", "\n").lstrip("\ufeff")
            if (item.get("exit_code") == 0 and re.search(path, command.replace("\\", "/"))
                    and skill_text.replace("\r\n", "\n").strip() in output):
                selected = True
    return answer, commands, completed, selected


def run_case(case_path, case, args, codex):
    work = Path(build_workdir(str(case_path.parent), case, args.skill, with_skill=False)).resolve()
    try:
        skill = work / ".agents" / "skills" / args.skill
        shutil.copytree(Path(ROOT) / "kit" / "skills" / args.skill, skill)
        skill_text = (skill / "SKILL.md").read_text(encoding="utf-8")
        before = repository_state(work)
        command = [codex, "--ask-for-approval", "never", "exec", "--ephemeral", "--json",
                   "--sandbox", "workspace-write", "-C", str(work)]
        if args.model:
            command += ["--model", args.model]
        command += [f"(현재 시각: {case['now']})\n\n{case['prompt']}"]
        env = {**os.environ, **{key: value.replace("{work}", str(work))
                                for key, value in case.get("env", {}).items()},
               "KIT_EVAL_FIXTURES": str(case_path.parent / "fixtures")}
        try:
            proc = subprocess.run(command, cwd=work, env=env, stdin=subprocess.DEVNULL,
                                  capture_output=True, text=True, timeout=args.timeout,
                                  encoding="utf-8", errors="replace")  # Windows 기본(cp949)으로 읽으면 한글 출력에서 stdout이 비어 버림
            stdout, stderr, returncode = proc.stdout, proc.stderr, proc.returncode
        except subprocess.TimeoutExpired as error:
            stdout = (error.stdout or b"").decode("utf-8", errors="replace")
            stderr, returncode = f"{args.timeout}초 제한 초과", None

        try:
            after = repository_state(work)
            changed = [name for name in before if before[name] != after[name]]
        except (OSError, subprocess.CalledProcessError):
            changed = ["실행 후 Git 저장소 상태를 읽을 수 없음"]
        answer, commands, completed, selected = read_trace(stdout, work, args.skill, skill_text)
        execution_ok = returncode == 0 and completed and bool(answer.strip())
        checks = grade(case, answer, commands, workdir=work, judge=args.judge_fn)["checks"] if execution_ok else []
        checks += [
            {"name": "Codex 실행 완료", "ok": execution_ok,
             "detail": "" if execution_ok else stderr.strip()[-500:] or f"종료 코드 {returncode}"},
            {"name": "시험용 스킬 자동 선택", "ok": selected,
             "detail": "" if selected else "시험용 SKILL.md 본문을 읽은 성공 기록 없음"},
            {"name": "파일·스테이징·커밋 상태 유지", "ok": not changed,
             "detail": ", ".join(changed)},
        ]
        return {"case": case["id"], "passed": all(check["ok"] for check in checks),
                "checks": checks, "answer": answer, "commands": commands}
    finally:
        shutil.rmtree(work, ignore_errors=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--skill", required=True)
    parser.add_argument("--case", help="시나리오 ID (생략하면 해당 스킬의 모든 시나리오)")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--timeout", type=int, default=180, help="시나리오 1회당 제한 시간(초)")
    parser.add_argument("--codex", default=cli_bin.cli("codex", "CODEX_BIN"))
    parser.add_argument("--model")
    parser.add_argument("--keep-installed", action="store_true", help="설치된 같은 이름 스킬을 끄지 않음")
    parser.add_argument("--judge", action="store_true",
                        help="답변을 보는 정확성 항목(any)을 AI가 뜻으로 판정 (run.py --judge와 같음, Claude 구독 사용량)")
    parser.add_argument("--judge-model", default="haiku", help="AI 채점 모델 (기본 haiku)")
    parser.add_argument("--claude", default=cli_bin.cli("claude", "CLAUDE_BIN"), help="AI 채점에 쓸 claude")
    parser.add_argument("--output", type=Path, help="답변과 명령을 포함한 JSON 결과 저장 경로")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-z0-9-]+", args.skill) or args.repeat < 1 or args.timeout < 1:
        parser.error("스킬 이름, 반복 횟수 또는 제한 시간이 올바르지 않습니다")
    args.judge_fn = None
    if args.judge:
        from judge import Judge
        args.judge_fn = Judge(model=args.judge_model, claude=args.claude)
    codex = shutil.which(args.codex)
    if not codex:
        parser.error("Codex CLI를 찾을 수 없습니다")
    base = Path(ROOT) / "evals" / args.skill / "scenarios"
    paths = sorted(path for path in base.glob("*/case.json")
                   if not args.case or path.parent.name == args.case)
    if not paths:
        parser.error(f"시나리오가 없습니다 ({base})")
    cases = [(path, json.loads(path.read_text(encoding="utf-8"))) for path in paths]
    for path, case in cases:
        if (case.get("draft") or case.get("todo") or not case.get("checks")
                or any(check.get("scope", "answer") not in {"answer", "first_cause", "commands"}
                       for check in case["checks"])):
            parser.error(f"확정된 읽기 전용 시나리오만 지원합니다 ({path.parent.name})")

    results = []
    # 설치본(~/.agents/skills/<스킬>)이 먼저 읽히면 저장소의 고친 스킬 대신 예전 버전을 시험하므로 시험 동안만 끈다
    with InstalledSkillOff(args.skill, enabled=not args.keep_installed):
        for path, case in cases:
            for attempt in range(1, args.repeat + 1):
                print(f"== {case['id']} ({attempt}/{args.repeat})", flush=True)
                result = run_case(path, case, args, str(Path(codex).resolve()))
                result["attempt"] = attempt
                results.append(result)
                for check in result["checks"]:
                    mark = "통과" if check["ok"] else "실패"
                    print(f"  {mark} {check['name']}  {check['detail']}".rstrip(), flush=True)
    passed = sum(result["passed"] for result in results)
    print(f"결과: {passed}회 통과, {len(results) - passed}회 실패")
    if args.judge_fn:
        print(f"AI 채점: 호출 {args.judge_fn.calls}번 · ${args.judge_fn.cost:.3f} (같은 답은 캐시)")
    if args.output:
        args.output.write_text(json.dumps(results, ensure_ascii=False, indent=2) + "\n",
                               encoding="utf-8")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
