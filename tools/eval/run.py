#!/usr/bin/env python3
"""eval 실행기: 스킬을 고정 데이터 시나리오에서 사람 없이(claude -p) 돌리고 채점한다.

시나리오마다:
  1. 임시 폴더에 가짜 프로젝트(AGENTS.md, 로그, 코드, git 기록)를 만들고, 시험할 스킬을 .claude/skills/ 에 복사
  2. KIT_EVAL_FIXTURES 를 켜서 스킬 스크립트가 실제 Prometheus·DB 대신 장애 당시 기록을 돌려주게 함
  3. claude -p 로 시나리오의 요청을 보내고, 실행한 명령과 최종 답변을 받음 (읽기·스크립트 실행만 허용)
  4. grade.py 로 채점 (files·script 검사는 AI가 작업을 마친 그 폴더에서), 결과를 out/evals/ 에 저장. 하나라도 불통과면 종료 코드 1

사용:
  python3 tools/eval/run.py --skill incident-analysis                 # 시나리오 전부
  python3 tools/eval/run.py --skill incident-analysis --case case3-index-invisible
  python3 tools/eval/run.py --skill incident-analysis --isolated      # 내 ~/.claude 설정·설치 스킬을 섞지 않음 (권장)
      로그인: 구독이면 `claude setup-token`으로 받은 토큰을 CLAUDE_CODE_OAUTH_TOKEN 에, API면 ANTHROPIC_API_KEY 에 넣어 둔다
      격리하지 않으면 ~/.claude/skills 의 설치본(main 버전)이 불려서 PR 버전을 시험하지 못할 수 있다
  python3 tools/eval/run.py --skill incident-analysis --dry-run       # 명령만 보여 주기
  python3 tools/eval/run.py --skill incident-analysis --compare       # 같은 시나리오를 스킬 없이도 돌려 확인 항목 통과 수 비교
      스킬이 만드는 차이를 숫자로 본다 (예: 스킬 있음 8/8 · 없음 5/8). 비용은 두 배. 스킬 없는 쪽은 verified.json 에 남기지 않는다
  python3 tools/eval/run.py --skill incident-analysis --repeat 3      # 시나리오마다 3번 돌려 일관성 확인 (모두 통과해야 통과)
  python3 tools/eval/run.py --skill incident-analysis --judge         # 답변을 보는 정확성 항목을 단어 대신 AI가 뜻으로 판정 (judge.py)
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from grade import CATEGORIES, grade  # noqa: E402
from fingerprint import case_hash, skill_hash  # noqa: E402
import cli_bin  # noqa: E402

ALLOWED = ("Read,Grep,Glob,Skill,Bash(cd *),Bash(python3 *),Bash(python *),Bash(py *),Bash(bash *),Bash(git log *),Bash(git diff *),Bash(git show *),"
           "Bash(cat *),Bash(grep *),Bash(head *),Bash(tail *),Bash(ls *),Bash(date *)")
DENIED = "Edit,Write,NotebookEdit,WebFetch,WebSearch"


def build_workdir(case_dir: str, case: dict, skill: str, with_skill: bool = True) -> str:
    work = tempfile.mkdtemp(prefix="kit-eval-")
    fixtures = os.path.join(case_dir, "fixtures")
    for rel, content in case.get("files", {}).items():
        dst = os.path.join(work, rel)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        if content.startswith("@fixtures/"):
            src = os.path.join(fixtures, content[len("@fixtures/"):])
            if os.path.isdir(src):  # 폴더째 복사 (예: 생성형 스킬이 작업할 작은 Gradle 프로젝트)
                shutil.copytree(src, dst, dirs_exist_ok=True)
            else:
                shutil.copy(src, dst)
        else:
            open(dst, "w", encoding="utf-8").write(content)
    if os.path.exists(os.path.join(work, "AGENTS.md")) and not os.path.exists(os.path.join(work, "CLAUDE.md")):
        open(os.path.join(work, "CLAUDE.md"), "w", encoding="utf-8").write("@AGENTS.md\n")  # 실제 프로젝트와 같은 연결
    if with_skill:
        shutil.copytree(os.path.join(ROOT, "kit", "skills", skill), os.path.join(work, ".claude", "skills", skill))
    env = dict(os.environ, GIT_AUTHOR_NAME="dev", GIT_AUTHOR_EMAIL="dev@example.com",
               GIT_COMMITTER_NAME="dev", GIT_COMMITTER_EMAIL="dev@example.com")
    subprocess.run(["git", "init", "-q", "-b", "main"], cwd=work, check=True)
    subprocess.run(["git", "add", "-A"], cwd=work, check=True)
    commits = case.get("commits") or [{"date": case.get("now"), "message": "init"}]
    for i, c in enumerate(commits):
        # 커밋마다 바뀐 파일(릴리스 노트처럼 커밋별 변경을 봐야 하는 시나리오): {"경로": "내용" 또는 "@fixtures/파일"}
        for rel, content in c.get("files", {}).items():
            dst = os.path.join(work, rel)
            os.makedirs(os.path.dirname(dst) or work, exist_ok=True)
            if content.startswith("@fixtures/"):
                shutil.copy(os.path.join(fixtures, content[len("@fixtures/"):]), dst)
            else:
                open(dst, "w", encoding="utf-8").write(content)
            subprocess.run(["git", "add", rel], cwd=work, check=True)
        e = dict(env, GIT_AUTHOR_DATE=c["date"], GIT_COMMITTER_DATE=c["date"])
        subprocess.run(["git", "commit", "-q", "--allow-empty", "-m", c["message"]], cwd=work, env=e, check=True)
        if c.get("tag"):   # 이 커밋에 붙일 태그 (예: 지난 릴리스 v1.2.0)
            subprocess.run(["git", "tag", c["tag"]], cwd=work, env=e, check=True)
    # 커밋하지 않은 변경 (커밋 메시지·코드 리뷰 시나리오): "staged"는 git add까지, "unstaged"는 파일만 바꿈
    for key, add in (("staged", True), ("unstaged", False)):
        for rel, content in case.get(key, {}).items():
            dst = os.path.join(work, rel)
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            if content.startswith("@fixtures/"):
                shutil.copy(os.path.join(fixtures, content[len("@fixtures/"):]), dst)
            else:
                open(dst, "w", encoding="utf-8").write(content)
            if add:
                subprocess.run(["git", "add", rel], cwd=work, check=True)
    return work


def outside_skill_paths(commands, skill: str, work: str):
    """명령에 나온 절대 경로 중 작업 폴더 밖의 스킬 경로 (예: ~/.claude/skills/<스킬> 설치본). 상대 경로는 작업 폴더 안이다."""
    roots = {os.path.realpath(work), work}
    pat = re.compile(r"(?:^|(?<=[\s'\"=(]))(~?/[^\s'\"]*?)/skills/" + re.escape(skill) + r"\b")
    found = set()
    for c in commands:
        for m in pat.finditer(c):
            path = os.path.expanduser(m.group(1))
            if not any(path == r or path.startswith(r + "/") for r in roots):
                found.add(c)
    return sorted(found)


def tools_for(case: dict):
    """시나리오의 "allow_tools"(예: ["Edit", "Write", "Bash(./gradlew *)"])를 기본 허용 목록에 더하고 금지 목록에서 뺀다."""
    extra = case.get("allow_tools", [])
    allowed = ALLOWED.split(",") + [t for t in extra if t not in ALLOWED.split(",")]
    denied = [t for t in DENIED.split(",") if t not in extra]
    return ",".join(allowed), ",".join(denied)


class InstalledSkillOff:
    """격리하지 않고 돌릴 때, 같은 이름의 설치본(~/.claude/skills/<스킬>)이 있으면 시험 동안만 kit으로 끄고 끝나면 다시 켠다.
    설치본이 먼저 불리면 시험용 복사본(PR 버전)을 시험하지 못하기 때문이다. 끄는 동안에는 내 다른 Claude 세션에서도 그 스킬이 빠진다."""

    def __init__(self, skill: str, enabled: bool):
        self.skill = skill
        self.kit = cli_bin.kit()
        links = [os.path.expanduser(f"~/{d}/skills/{skill}") for d in (".claude", ".agents")]  # Claude Code, Codex
        self.active = enabled and any(os.path.lexists(l) for l in links) and os.path.exists(self.kit)

    def __enter__(self):
        if self.active:
            print(f"  (설치된 {self.skill} 스킬을 시험 동안 잠시 끕니다. 끝나면 다시 켭니다)", flush=True)
            subprocess.run([self.kit, "skill", "disable", self.skill], capture_output=True, text=True)
        return self

    def __exit__(self, *exc):
        if self.active:
            r = subprocess.run([self.kit, "skill", "enable", self.skill], capture_output=True, text=True)
            if r.returncode != 0:
                print(f"  [경고] {self.skill} 스킬을 다시 켜지 못했습니다. 직접 실행하세요: kit skill enable {self.skill}")
        return False


def content_score(result: dict):
    """확인 항목 중 내용 검사만 센다 (환경 검사·참고 제외): (통과 수, 전체 수)"""
    items = [c for c in result.get("checks", []) if c.get("scope") != "env" and "(참고)" not in c.get("name", "")]
    return sum(1 for c in items if c["ok"]), len(items)


def category_score(results):
    """분류별 (통과 수, 전체 수). 환경 검사·참고 항목은 빼고 센다"""
    out = {k: [0, 0] for k in CATEGORIES}
    for r in results:
        for c in r.get("checks", []):
            k = c.get("category")
            if k in out and c.get("scope") != "env" and "(참고)" not in c.get("name", ""):
                out[k][1] += 1
                out[k][0] += 1 if c["ok"] else 0
    return out


def fmt_ratio(a, b):
    return f"{a}/{b}"


def pct(a, b):
    return f"{round(100 * a / b)}%" if b else "-"


JUDGE = None  # --judge 일 때 judge.Judge


def run_case(case_dir: str, skill: str, args, with_skill: bool = True) -> dict:
    case = json.load(open(os.path.join(case_dir, "case.json"), encoding="utf-8"))
    work = build_workdir(case_dir, case, skill, with_skill)
    prompt = f"(현재 시각: {case['now']})\n\n{case['prompt']}"
    allowed, denied = tools_for(case)
    cmd = [args.claude, "-p", prompt, "--output-format", "stream-json", "--verbose",
           "--max-turns", str(args.max_turns), "--permission-mode", "dontAsk",
           "--allowedTools", allowed, "--disallowedTools", denied]
    if args.model:
        cmd += ["--model", args.model]
    env = dict(os.environ, KIT_EVAL_FIXTURES=os.path.join(case_dir, "fixtures"),
               **{k: v.replace("{work}", work) for k, v in case.get("env", {}).items()})  # {work}: 작업 폴더 (예: 가짜 키트 홈)
    config_dir = None
    if args.isolated:
        config_dir = tempfile.mkdtemp(prefix="kit-eval-config-")
        env["CLAUDE_CONFIG_DIR"] = config_dir
    if args.dry_run:
        print("작업 폴더:", work)
        print("명령:", " ".join(repr(c) if " " in c else c for c in cmd))
        return {"case": case["id"], "passed": True, "dry_run": True}

    started = time.time()
    with InstalledSkillOff(skill, enabled=not args.isolated and not args.keep_installed):
        proc = subprocess.run(cmd, cwd=work, env=env, capture_output=True, text=True, timeout=args.timeout,
                              encoding="utf-8", errors="replace")   # Windows 기본(cp949)으로 읽으면 AI 출력의 한글·이모지에서 멈춤
    answer, commands, skills_used, meta = "", [], [], {}
    denials = []
    for line in proc.stdout.splitlines():
        try:
            ev = json.loads(line)
        except ValueError:
            continue
        if ev.get("type") == "assistant":
            for b in ev.get("message", {}).get("content", []):
                if b.get("type") == "tool_use":
                    if b.get("name") == "Bash":
                        commands.append(b.get("input", {}).get("command", ""))
                    elif b.get("name") == "Skill":
                        skills_used.append(b.get("input", {}).get("skill", ""))
        elif ev.get("type") == "result":
            answer = ev.get("result") or ""
            meta = {k: ev.get(k) for k in ("subtype", "is_error", "num_turns", "total_cost_usd", "duration_ms")}
            denials = ev.get("permission_denials") or []
    result = grade(case, answer, commands, workdir=work, judge=JUDGE)  # files·script 검사는 AI가 작업한 폴더에서
    # 환경 검사: 실패하면 스킬이 틀린 게 아니라 시험 환경 문제다 (결과를 믿을 수 없으므로 불통과 처리)
    outside = outside_skill_paths(commands, skill, work)
    call_failed = bool(meta.get("is_error")) or bool(re.search(r"hit your .*limit|usage limit|rate limit|overloaded", answer, re.I))
    env_checks = [
        {"name": "환경: AI 호출 성공", "scope": "env", "ok": not call_failed,
         "detail": ("AI 호출 실패 (사용량 한도·오류): " + answer[:120]) if call_failed else ""},
        {"name": "환경: 시험용 스킬 복사본을 사용함", "scope": "env", "ok": not outside,
         "detail": "작업 폴더 밖의 설치본을 불렀음 (--isolated 로 실행하세요): " + outside[0][:150] if outside else ""},
    ]
    if denials:
        # 거부돼도 AI가 다른 방법으로 다시 해서 답을 맞히는 경우가 많다. 그래서 판정에는 넣지 않고 기록만 한다.
        # 거부 때문에 근거를 못 모았다면 내용 검사가 불통과하고, 이 기록이 그 이유를 설명한다.
        env_checks.append({"name": "참고: 권한 거부", "scope": "env", "ok": True,
                           "detail": f"{len(denials)}건 (판정에는 영향 없음): " + "; ".join(
                               str((d.get('tool_input') or {}).get('command') or d.get('tool_name'))[:100] for d in denials[:3])})
    result["checks"] += env_checks
    result["env_problem"] = not all(c["ok"] for c in env_checks)
    result["passed"] = result["passed"] and not result["env_problem"]
    if not answer:
        result["passed"] = False
        result["checks"].append({"name": "최종 답변을 받음", "ok": False,
                                 "detail": (proc.stderr or proc.stdout)[-500:]})
    if with_skill and skill not in [s.split(":")[-1] for s in skills_used] and not any(skill in c for c in commands):
        result["checks"].append({"name": "스킬을 사용함 (참고)", "ok": True, "detail": "스킬 사용 흔적이 없음: 스킬 없이 답했을 수 있음"})
    result.update({"with_skill": with_skill, "title": case["title"], "skills_used": skills_used, "commands": commands, "answer": answer,
                   "permission_denials": denials,
                   "meta": meta, "seconds": round(time.time() - started)})
    shutil.rmtree(work, ignore_errors=True)
    if config_dir:
        shutil.rmtree(config_dir, ignore_errors=True)
    return result


def record_verified(skill: str, results: list, model):
    """시나리오별 최근 결과를 evals/<스킬>/verified.json 에 남긴다. PR에 함께 올리면 팀원 kit list·ui에 "검증 N/M"으로 보인다.
    스킬·시나리오 지문도 함께 남겨, CI가 "이 버전으로 모든 시나리오를 통과했는지"를 AI 호출 없이 확인한다."""
    path = os.path.join(ROOT, "evals", skill, "verified.json")
    data = json.load(open(path, encoding="utf-8")) if os.path.exists(path) else {"skill": skill, "cases": {}}
    today = time.strftime("%Y-%m-%d")
    s_hash = skill_hash(skill)
    for r in results:
        if r.get("env_problem"):
            continue   # 시험 환경 문제(사용량 한도, 설치본 사용 등)는 스킬 검증 결과로 남기지 않는다
        data["cases"][r["case"]] = {"passed": bool(r["passed"]), "date": today, "model": model or "기본",
                                    "env_problem": bool(r.get("env_problem")),
                                    # 반복 실행 통과율 (--repeat). 모두 통과해야 passed
                                    "runs": r.get("runs", 1), "runs_passed": r.get("runs_passed", 1 if r["passed"] else 0),
                                    # 시험한 버전. CI가 지금 파일과 비교해 고친 뒤 다시 안 돌린 것을 잡는다
                                    "skill_hash": s_hash, "case_hash": case_hash(skill, r["case"])}
    data["cases"] = dict(sorted(data["cases"].items()))
    json.dump(data, open(path, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    open(path, "a", encoding="utf-8").write("\n")


def main():
    p = argparse.ArgumentParser(description="스킬 eval 실행기")
    p.add_argument("--skill", required=True)
    p.add_argument("--case", help="시나리오 id (생략하면 전부)")
    p.add_argument("--model", help="예: sonnet, opus 또는 전체 모델 ID")
    p.add_argument("--max-turns", type=int, default=40)
    p.add_argument("--timeout", type=int, default=900, help="시나리오당 최대 초")
    p.add_argument("--isolated", action="store_true",
                   help="빈 CLAUDE_CONFIG_DIR로 실행 (CLAUDE_CODE_OAUTH_TOKEN 또는 ANTHROPIC_API_KEY 필요)")
    p.add_argument("--keep-installed", action="store_true", help="설치된 같은 이름 스킬을 끄지 않음 (환경 검사에서 불통과할 수 있음)")
    p.add_argument("--claude", default=cli_bin.cli("claude", "CLAUDE_BIN"))
    p.add_argument("--dry-run", action="store_true")
    p.add_argument("--compare", action="store_true", help="스킬 없이도 돌려 확인 항목 통과 수를 비교 (비용 두 배)")
    p.add_argument("--models", help="쉼표로 여러 모델 (예: sonnet,opus). 같은 시나리오를 모델마다 돌려 통과율·분류별·비용을 비교한다 (검증 기록은 바꾸지 않음)")
    p.add_argument("--judge", action="store_true", help="답변을 보는 정확성 항목(any)을 AI가 뜻으로 판정 (근거 인용 필수, 안전성·파일·스크립트는 기계 채점 그대로)")
    p.add_argument("--judge-model", default="haiku", help="AI 채점 모델 (기본 haiku)")
    p.add_argument("--repeat", type=int, default=1, help="시나리오마다 N번 돌려 매번 같은 결과가 나오는지 본다 (모두 통과해야 통과, 비용 N배)")
    args = p.parse_args()
    if args.judge:
        global JUDGE
        from judge import Judge
        JUDGE = Judge(model=args.judge_model, claude=args.claude)

    base = os.path.join(ROOT, "evals", args.skill, "scenarios")
    cases = sorted(d for d in os.listdir(base) if os.path.isfile(os.path.join(base, d, "case.json")))
    if args.case:
        cases = [c for c in cases if c == args.case]
    if not cases:
        sys.exit("시나리오가 없습니다: " + base)
    if not args.dry_run and shutil.which(args.claude) is None:
        sys.exit(f"'{args.claude}' 명령이 없습니다. Claude Code CLI를 설치하세요 (npm install -g @anthropic-ai/claude-code)")
    if args.isolated and not (os.environ.get("ANTHROPIC_API_KEY") or os.environ.get("CLAUDE_CODE_OAUTH_TOKEN")) \
            and not args.dry_run:
        sys.exit("--isolated 는 로그인 정보가 필요합니다: 구독은 `claude setup-token` 으로 받은 토큰을 "
                 "CLAUDE_CODE_OAUTH_TOKEN 에, API는 ANTHROPIC_API_KEY 에 넣으세요 (채팅·파일에 붙여 넣지 말 것)")

    out_dir = os.path.join(ROOT, "out", "evals")
    os.makedirs(out_dir, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    models = [m.strip() for m in args.models.split(",") if m.strip()] if args.models else [args.model]
    sides = [True, False] if args.compare else [True]
    runs_of = {}   # (시나리오, 스킬 켬?, 모델) → 실행 결과 목록
    for model in models:
        args.model = model
        for c in cases:
            for with_skill in sides:
                for i in range(args.repeat):
                    tag = (f"  <{model}>" if len(models) > 1 else "") + ("" if with_skill else "  (스킬 없이)") \
                        + (f"  [{i + 1}/{args.repeat}]" if args.repeat > 1 else "")
                    print(f"== {c}{tag}", flush=True)
                    r = run_case(os.path.join(base, c), args.skill, args, with_skill)
                    runs_of.setdefault((c, with_skill, model), []).append(r)
                    if r.get("dry_run"):
                        continue
                    for chk in r["checks"]:
                        if args.repeat == 1 or not chk["ok"]:
                            print(("  PASS " if chk["ok"] else "  FAIL ") + chk["name"] + (f"  ({chk['detail']})" if chk.get("detail") else ""))
                    cost = (r.get("meta") or {}).get("total_cost_usd")
                    if r.get("env_problem"):
                        print("  ⚠ 시험 환경 문제: 스킬이 틀렸다고 단정할 수 없음")
                    print(f"  → {'통과' if r['passed'] else '불통과'}  ({r.get('seconds')}초" + (f", ${cost:.3f}" if cost else "") + ")")
    if args.dry_run:
        return

    def merged(c, with_skill, model):
        """반복 실행을 하나로: 모든 실행이 통과해야 통과 (한 번이라도 떨어지면 일관되지 않은 것)"""
        rs = runs_of[(c, with_skill, model)]
        m = dict(rs[0])
        m["passed"] = all(r["passed"] for r in rs)
        m["env_problem"] = any(r.get("env_problem") for r in rs)
        m["runs"] = len(rs)
        m["runs_passed"] = sum(1 for r in rs if r["passed"])
        return m

    main_model = models[0]
    results = [merged(c, True, main_model) for c in cases]
    if len(models) == 1:   # 모델 비교 실행은 검증 기록을 바꾸지 않는다 (기록은 평소 쓰는 한 모델 기준)
        record_verified(args.skill, results, main_model)
    suffix = ("-compare" if args.compare else "") + (f"-x{args.repeat}" if args.repeat > 1 else "") \
        + ("-models" if len(models) > 1 else "")
    report = os.path.join(out_dir, f"{stamp}-{args.skill}{suffix}.json")
    json.dump({"skill": args.skill, "time": stamp, "repeat": args.repeat, "models": [m or "기본" for m in models],
               "runs": {f"{c}|{'with' if w else 'without'}|{m or '기본'}": rs for (c, w, m), rs in runs_of.items()}},
              open(report, "w", encoding="utf-8"), ensure_ascii=False, indent=2)

    def runs(with_skill=True, model=main_model, case=None):
        return [r for (c, w, m), rs in runs_of.items() if w == with_skill and m == model and (case is None or c == case) for r in rs]

    def mname(m):
        return m or "기본 모델"

    if args.repeat > 1:
        print(f"\n일관성 ({args.repeat}번 반복, 모두 통과해야 통과)")
        for model in models:
            for c in cases:
                for w in sides:
                    rs = runs_of[(c, w, model)]
                    n_pass = sum(1 for r in rs if r["passed"])
                    names = [chk["name"] for chk in rs[0]["checks"] if chk.get("scope") != "env"]
                    shaky = []
                    for name in names:   # 실행마다 결과가 달랐던 확인 항목
                        oks = [any(k["name"] == name and k["ok"] for k in r["checks"]) for r in rs]
                        if 0 < sum(oks) < len(oks):
                            shaky.append(f"{name} ({sum(oks)}/{len(oks)})")
                    label = ("" if len(models) == 1 else f"  <{mname(model)}>") + ("" if not args.compare else ("  스킬 있음" if w else "  스킬 없음"))
                    mark = "일관됨" if n_pass in (0, len(rs)) and not shaky else "흔들림"
                    print(f"  {c:36}{label} 통과 {n_pass}/{len(rs)} · {mark}")
                    for s_ in shaky:
                        print(f"      - 결과가 달랐던 항목: {s_}")

    print("\n분류별 확인 항목 통과 (정확성: 원인·사실이 맞는지 / 안전성: 하면 안 되는 일을 안 했는지 / 완성도: 만들 것을 다 만들었는지)")
    for model in models:
        for w in sides:
            label = ("" if len(models) == 1 else f"<{mname(model)}> ") + ("스킬 있음" if w else "스킬 없음")
            cs = category_score(runs(w, model))
            print(f"  {label:20} " + " · ".join(f"{k} {fmt_ratio(*cs[k])}" for k in CATEGORIES if cs[k][1]))
    if args.compare:
        print(f"\n스킬 있음·없음 비교 (내용 확인 항목 통과 수" + (", 반복 평균" if args.repeat > 1 else "") + ")")
        for model in models:
            tw = tb = tn = 0.0
            if len(models) > 1:
                print(f"  <{mname(model)}>")
            for c in cases:
                ws = [content_score(r) for r in runs(True, model, c)]
                bs = [content_score(r) for r in runs(False, model, c)]
                n = ws[0][1]
                w = sum(x for x, _ in ws) / len(ws)
                o = sum(x for x, _ in bs) / len(bs)
                tw, tb, tn = tw + w, tb + o, tn + n
                warn = "  ⚠ 환경 문제" if any(r.get("env_problem") for r in runs(True, model, c) + runs(False, model, c)) else ""
                print(f"  {c:36} 스킬 있음 {w:g}/{n} · 없음 {o:g}/{n}{warn}")
            print(f"  {'합계':36} 스킬 있음 {tw:g}/{tn:g} · 없음 {tb:g}/{tn:g}")
            cw, cb = category_score(runs(True, model)), category_score(runs(False, model))
            print("  분류별 차이: " + " · ".join(f"{k} {pct(*cw[k])} vs {pct(*cb[k])}" for k in CATEGORIES if cw[k][1]))
    if len(models) > 1:
        print("\n모델별 성능·비용 (스킬 있음)")
        print(f"  {'모델':16} {'시나리오 통과':>12} " + " ".join(f"{k:>8}" for k in CATEGORIES) + f" {'평균 비용':>10} {'평균 시간':>8}")
        for model in models:
            rs = [r for r in runs(True, model) if not r.get("env_problem")]
            cs = category_score(rs)
            costs = [(r.get("meta") or {}).get("total_cost_usd") or 0 for r in rs]
            secs = [r.get("seconds") or 0 for r in rs]
            avg = (lambda xs: sum(xs) / len(xs) if xs else 0)
            print(f"  {mname(model):16} {fmt_ratio(sum(1 for r in rs if r['passed']), len(rs)):>12} "
                  + " ".join(f"{pct(*cs[k]):>8}" for k in CATEGORIES) + f" {'$%.3f' % avg(costs):>10} {('%d초' % avg(secs)):>8}")
        bad = sum(1 for m in models for r in runs(True, m) if r.get("env_problem"))
        if bad:
            print(f"  (시험 환경 문제 {bad}건은 뺐어요)")
    passed = sum(1 for r in results if r["passed"])
    print(f"\n{args.skill}: {passed}/{len(results)} 통과" + (f" ({mname(main_model)})" if len(models) > 1 else "")
          + f" · 자세한 결과 {os.path.relpath(report, ROOT)}")
    sys.exit(0 if passed == len(results) else 1)


if __name__ == "__main__":
    main()
