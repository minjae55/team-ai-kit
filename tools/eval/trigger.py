#!/usr/bin/env python3
"""트리거 시험: 평소 말투의 요청에서 AI가 맞는 팀 스킬을 고르는지 본다.

스킬이 아무리 좋아도 써야 할 때 안 불리면 효과가 0이다. 사용 기록에는 "불린 때"만 남아서 놓친 경우가 안 보이므로 따로 잰다.

요청마다:
  1. 임시 폴더에 작은 Spring 예제 프로젝트를 만들고 팀 스킬 전부를 .claude/skills/ 에 복사
  2. claude -p 로 요청을 보내고, 처음 부른 스킬을 본다. 스킬을 부르는 순간 멈춰서 작업은 하지 않는다 (사용량 절약)
  3. evals/triggers.json 의 기대 스킬과 비교. 기대가 null 이면 어떤 팀 스킬도 부르면 안 된다

사용:
  python3 tools/eval/trigger.py                       # 전부 (요청 36개, 구독 사용량 사용)
  python3 tools/eval/trigger.py --skill query-analysis
  python3 tools/eval/trigger.py --dry-run
결과는 out/evals/<시각>-triggers.json 에 남는다 (요청 문장이 들어 있어 커밋하지 않음).
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import cli_bin  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PROJECT = os.path.join(ROOT, "evals", "project-map", "scenarios", "case1-order-payment-flow", "fixtures", "shop")
ALLOWED = "Skill,Read,Grep,Glob"
DENIED = "Bash,Edit,Write,NotebookEdit,WebFetch,WebSearch,Agent,Task"


def team_skills():
    base = os.path.join(ROOT, "kit", "skills")
    return sorted(d for d in os.listdir(base) if os.path.isfile(os.path.join(base, d, "SKILL.md")))


def build_workdir():
    work = tempfile.mkdtemp(prefix="kit-eval-trigger-")
    shutil.copytree(PROJECT, work, dirs_exist_ok=True)
    for s in team_skills():
        shutil.copytree(os.path.join(ROOT, "kit", "skills", s), os.path.join(work, ".claude", "skills", s))
    subprocess.run(["git", "init", "-q", "-b", "main"], cwd=work, check=True)
    subprocess.run(["git", "add", "-A"], cwd=work, check=True)
    subprocess.run(["git", "-c", "user.name=dev", "-c", "user.email=dev@example.com", "commit", "-q", "-m", "init"],
                   cwd=work, check=True)
    return work


def first_skill(prompt, args):
    """처음 부른 스킬 이름 (없으면 None)과 비용·오류"""
    work = build_workdir()
    cmd = [args.claude, "-p", prompt, "--output-format", "stream-json", "--verbose",
           "--max-turns", str(args.max_turns), "--permission-mode", "dontAsk",
           "--allowedTools", ALLOWED, "--disallowedTools", DENIED]
    if args.model:
        cmd += ["--model", args.model]
    env = dict(os.environ, KIT_EVAL_FIXTURES=work)   # 이 시험의 대화는 사용 기록에 남지 않게
    got, cost, error = None, None, ""
    started = time.time()
    proc = subprocess.Popen(cmd, cwd=work, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                            encoding="utf-8", errors="replace")   # Windows 기본(cp949)으로 읽으면 한글에서 멈춤
    try:
        for line in proc.stdout:
            if time.time() - started > args.timeout:
                error = "시간 초과"
                break
            try:
                ev = json.loads(line)
            except ValueError:
                continue
            if ev.get("type") == "assistant":
                for b in ev.get("message", {}).get("content", []):
                    if b.get("type") == "tool_use" and b.get("name") == "Skill":
                        got = (b.get("input", {}).get("skill") or "").split(":")[-1]
                        break
                if got:
                    break   # 스킬을 고르면 거기서 멈춘다: 작업까지 시킬 필요 없음
            elif ev.get("type") == "result":
                cost = ev.get("total_cost_usd")
                if ev.get("is_error") and ev.get("subtype") not in ("error_max_turns",):
                    error = (ev.get("result") or ev.get("subtype") or "")[:150]
    finally:
        if proc.poll() is None:
            proc.kill()
        proc.wait()
        shutil.rmtree(work, ignore_errors=True)
    return got, cost, error, round(time.time() - started)


def main():
    p = argparse.ArgumentParser(description="스킬 트리거 시험")
    p.add_argument("--skill", help="이 스킬을 기대하는 요청과 null 요청만")
    p.add_argument("--model")
    p.add_argument("--max-turns", type=int, default=4)
    p.add_argument("--timeout", type=int, default=180, help="요청당 최대 초")
    p.add_argument("--jobs", type=int, default=4, help="동시에 돌릴 요청 수")
    p.add_argument("--claude", default=cli_bin.cli("claude", "CLAUDE_BIN"))
    p.add_argument("--dry-run", action="store_true")
    args = p.parse_args()

    cases = json.load(open(os.path.join(ROOT, "evals", "triggers.json"), encoding="utf-8"))["cases"]
    skills = team_skills()
    unknown = sorted({c["expect"] for c in cases if c["expect"] and c["expect"] not in skills})
    if unknown:
        sys.exit("triggers.json 에 없는 스킬이 있습니다: " + ", ".join(unknown))
    if args.skill:
        cases = [c for c in cases if c["expect"] in (args.skill, None)]
    if args.dry_run:
        for c in cases:
            print(f"{c['expect'] or '(없음)':24} {c['prompt']}")
        print(f"\n요청 {len(cases)}개 · 스킬 {len(skills)}개")
        return
    if shutil.which(args.claude) is None:
        sys.exit(f"'{args.claude}' 명령이 없습니다. Claude Code CLI를 설치하세요")

    print(f"요청 {len(cases)}개를 {args.jobs}개씩 돌립니다 (스킬을 고르는 순간 멈춤)\n", flush=True)
    with ThreadPoolExecutor(max_workers=args.jobs) as ex:
        outs = list(ex.map(lambda c: first_skill(c["prompt"], args), cases))

    results, by_skill, false_hits, errors = [], {}, [], []
    for c, (got, cost, error, sec) in zip(cases, outs):
        exp = c["expect"]
        team_got = got if got in skills else None
        ok = (team_got == exp) if not error else False
        results.append({"prompt": c["prompt"], "expect": exp, "got": got, "ok": ok, "error": error,
                        "cost": cost, "seconds": sec})
        if error:
            errors.append((c, error))
        if exp:
            hit = by_skill.setdefault(exp, [0, 0, []])
            hit[1] += 1
            if ok:
                hit[0] += 1
            else:
                hit[2].append((c["prompt"], got))
        elif team_got:
            false_hits.append((c["prompt"], team_got))

    print("스킬별 (맞게 부른 수 / 요청 수)")
    for s in skills:
        if s not in by_skill:
            continue
        h, n, misses = by_skill[s]
        print(f"  {'OK  ' if h == n else 'MISS'} {s:24} {h}/{n}")
        for prompt, got in misses:
            print(f"         - \"{prompt}\" → {got or '스킬 안 부름'}")
    negatives = [c for c in cases if not c["expect"]]
    print(f"\n스킬이 필요 없는 요청에서 잘못 부름: {len(false_hits)}/{len(negatives)}")
    for prompt, got in false_hits:
        print(f"  - \"{prompt}\" → {got}")
    if errors:
        print(f"\n⚠ 시험 환경 문제 {len(errors)}건 (사용량 한도·시간 초과 등, 결과를 믿을 수 없음)")
        for c, e in errors[:5]:
            print(f"  - \"{c['prompt']}\": {e}")

    positives = [r for r in results if r["expect"]]
    hit_total = sum(1 for r in positives if r["ok"])
    total_cost = sum(r["cost"] or 0 for r in results)
    out_dir = os.path.join(ROOT, "out", "evals")
    os.makedirs(out_dir, exist_ok=True)
    report = os.path.join(out_dir, time.strftime("%Y%m%d-%H%M%S") + "-triggers.json")
    json.dump({"results": results}, open(report, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    print(f"\n맞게 부름 {hit_total}/{len(positives)} · 잘못 부름 {len(false_hits)}/{len(negatives)}"
          + (f" · 약 ${total_cost:.2f}" if total_cost else "") + f" · 자세한 결과 {os.path.relpath(report, ROOT)}")


if __name__ == "__main__":
    main()
