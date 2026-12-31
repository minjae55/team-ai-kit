#!/usr/bin/env python3
"""kit 태스크 경로와 Claude Code(기본 eval) 경로를 같은 시나리오·같은 모델로 돌려 점수를 비교한다.

  python3 tools/eval/kit_compare.py --cases code-review/case1-sql-injection-n-plus-1,debugging/case1-boxed-map-key --model sonnet

- Claude Code 경로: run.py와 같은 조건 (시나리오가 허용한 도구, 지침 없음)
- kit 경로: 태스크가 쓰는 조건 그대로 (ChatRunner의 권한 목록 "편집·테스트 자동 허용", prompts/chat-guide.md 지침, 지시 끝 [팀 AI 키트] 규칙)
  사람이 없으므로 허용 목록 밖은 거절된다 (화면에서는 사람에게 물어 허용할 수 있음: 이 비교의 한계)
결과는 out/kit-compare-*.json (요청 내용이 들어가므로 커밋하지 않는다)
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import cli_bin  # noqa: E402
import run  # noqa: E402

ROOT = run.ROOT
GUIDE = os.path.join(ROOT, "cli", "src", "main", "resources", "prompts", "chat-guide.md")
RUNNER = os.path.join(ROOT, "cli", "src", "main", "java", "kit", "ui", "WorkspaceRunner.java")
CHAT = os.path.join(ROOT, "cli", "src", "main", "java", "kit", "ui", "ChatRunner.java")


def java_const(path, name):
    """WorkspaceRunner의 문자열 상수(여러 줄 + 이어 붙이기)를 읽는다. 키트가 바뀌면 비교도 따라 바뀌게 소스에서 읽는다"""
    src = open(path, encoding="utf-8").read()
    m = re.search(r"static final String " + name + r" = (.*?);\n", src, re.S)
    out = ""
    for part in re.findall(r'"((?:[^"\\]|\\.)*)"|\b([A-Z_]+)\b', m.group(1)):
        out += part[0].encode().decode("unicode_escape").encode("latin-1").decode("utf-8") if part[0] else java_const(path, part[1])
    return out


def kit_rule():
    return java_const(RUNNER, "ASK_RULE").replace(java_const(RUNNER, "NEED_RULE"), java_const(RUNNER, "CLAUDE_PERM_RULE"))


def kit_tools(work):
    """ChatRunner.tools("test")와 같은 목록. 스킬은 팀원 PC에서는 ~/.claude/skills, 시험에서는 작업 폴더의 .claude/skills에 있다"""
    src = open(CHAT, encoding="utf-8").read()
    body = src[src.index("String[] tools(String mode, List<String> extra) {"):src.index("return new String[]{String.join(\",\", allowed), denied};")]
    base = re.findall(r'"((?:Read|Grep|Glob|Skill|TodoWrite|Agent|Task|Edit|Write|NotebookEdit|Bash\([^"]*\)))"', body)
    allowed = [t for t in base if "kit" not in t]
    for d in {os.path.join(work, ".claude", "skills"), os.path.join(work, ".claude", "skills").replace("\\", "/"), ".claude/skills", "~/.claude/skills"}:
        for r in ("bash", "python3", "python"):
            allowed.append(f"Bash({r} {d}/*)")
    denied = re.search(r'String denied = String\.join\(",",(.*?)\);', body, re.S).group(1)
    denied = re.findall(r'"([^"]+)"', denied)
    return ",".join(dict.fromkeys(allowed)), ",".join(denied)


class KitPath:
    """run.run_case가 claude를 부르는 순간 명령을 kit 경로 조건으로 바꾼다 (채점·작업 폴더 준비는 run.py 그대로)"""

    def __init__(self, claude):
        self.claude = claude
        self.real = run.subprocess.run

    def __enter__(self):
        def patched(cmd, *a, **kw):
            if isinstance(cmd, list) and cmd and cmd[0] == self.claude and "-p" in cmd:
                cmd = list(cmd)
                work = kw.get("cwd")
                allowed, denied = kit_tools(work)
                cmd[cmd.index("-p") + 1] += "\n\n" + kit_rule()
                cmd[cmd.index("--allowedTools") + 1] = allowed
                cmd[cmd.index("--disallowedTools") + 1] = denied
                cmd += ["--append-system-prompt-file", GUIDE]
            return self.real(cmd, *a, **kw)
        run.subprocess.run = patched
        return self

    def __exit__(self, *exc):
        run.subprocess.run = self.real


def score(r):
    checks = [c for c in r.get("checks", []) if c.get("scope") != "env" and "(참고)" not in c.get("name", "")]
    return sum(1 for c in checks if c["ok"]), len(checks)


def main():
    p = argparse.ArgumentParser(description="kit 경로와 Claude Code 경로 비교")
    p.add_argument("--cases", required=True, help="스킬/시나리오 쉼표 목록")
    p.add_argument("--model", default=None)
    p.add_argument("--max-turns", type=int, default=40)
    p.add_argument("--timeout", type=int, default=900)
    p.add_argument("--claude", default=cli_bin.cli("claude", "CLAUDE_BIN"))
    a = p.parse_args()
    args = argparse.Namespace(claude=a.claude, model=a.model, max_turns=a.max_turns, timeout=a.timeout,
                              isolated=False, keep_installed=True, dry_run=False)   # 설치된 스킬을 끄고 켜지 않는다 (사용자 환경 그대로, 두 경로 같은 조건)
    rows = []
    for spec in a.cases.split(","):
        skill, case = spec.strip().split("/")
        case_dir = os.path.join(ROOT, "evals", skill, "scenarios", case)
        row = {"case": spec}
        for name in ("claude_code", "kit"):
            print(f"… {spec} · {name}", flush=True)
            try:
                if name == "kit":
                    with KitPath(a.claude):
                        r = run.run_case(case_dir, skill, args, True)
                else:
                    r = run.run_case(case_dir, skill, args, True)
            except subprocess.TimeoutExpired:
                r = {"passed": False, "checks": [], "answer": "", "meta": {}, "seconds": a.timeout, "timeout": True}
            ok, total = score(r)
            row[name] = {"passed": r.get("passed"), "ok": ok, "total": total, "seconds": r.get("seconds"),
                         "cost": (r.get("meta") or {}).get("total_cost_usd"), "env_problem": r.get("env_problem"),
                         "denials": len(r.get("permission_denials") or []),
                         "failed": [c["name"] for c in r.get("checks", []) if not c["ok"]], "answer": (r.get("answer") or "")[:3000]}
            print(f"  {name}: {ok}/{total} {'통과' if r.get('passed') else '불통과'} · {r.get('seconds')}초 · 거절 {row[name]['denials']}", flush=True)
        rows.append(row)
    cc = sum(r["claude_code"]["ok"] for r in rows), sum(r["claude_code"]["total"] for r in rows)
    kt = sum(r["kit"]["ok"] for r in rows), sum(r["kit"]["total"] for r in rows)
    print(f"\n확인 항목 통과: Claude Code {cc[0]}/{cc[1]} · kit {kt[0]}/{kt[1]}"
          + (f" → kit은 Claude Code의 {round(100 * kt[0] / cc[0])}%" if cc[0] else ""))
    os.makedirs(os.path.join(ROOT, "out"), exist_ok=True)
    out = os.path.join(ROOT, "out", "kit-compare-" + time.strftime("%Y%m%d-%H%M%S") + ".json")
    json.dump({"model": a.model, "rows": rows}, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("결과:", out)


if __name__ == "__main__":
    main()
