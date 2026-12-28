#!/usr/bin/env python3
"""키트를 쓰면서 무엇이 나아졌는지 주별 표로 모은다 (근거 자료용). 읽기만 하고, 숫자만 남긴다.

모으는 것 (이 PC 기록):
  - 팀 스킬 사용: ~/.kit/usage.jsonl
  - 사람과 한 대화, 스킬을 쓴 대화, 그중 사람이 바로잡은 대화: ~/.claude/projects/*/*.jsonl
    (키트 eval·푸시 자동 리뷰·자동 감시 분석 대화는 뺀다. kit recap과 같은 기준)
  - 재발 감시: 고친 오류가 다시 나는지 (영어로 쓴 답변, 스킬을 부르지 않고 머리말만 단 답변)
  - 자동 감시 알림: ~/.kit/alerts/*.md (등급별 수, 분석 비용)
  - 배포: 키트 저장소 태그
  - 제출된 오류 → 수정: 키트 저장소 GitHub 이슈 (gh가 있으면)
  - 스킬 검증: evals/*/verified.json

대화 내용·요청 문장은 결과에 넣지 않는다 (이슈 제목은 이미 공개된 것이라 넣는다).

예:
  python3 tools/progress_report.py                        # out/progress-<날짜>.md
  python3 tools/progress_report.py --out docs/portfolio/progress.md --json out/mac.json
  python3 tools/progress_report.py --merge win.json        # 다른 PC(Windows)에서 만든 --json을 합쳐서 표로
"""
import argparse
import glob
import json
import os
import re
import subprocess
import sys
from datetime import date, datetime, timedelta, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# kit recap(Effect.CORRECTION)과 같은 말: 사람이 AI의 답을 바로잡은 신호
CORRECTION = re.compile(r"^\s*(아니|그게 아니|그거 말고|다시 해|다시해|틀렸|잘못|왜 그렇게|그렇게 말고)"
                        r"|(^|\s)아니(\s|야|요|$)|뭐\s?하고 있는|갑자기 .{0,30}왜|그건 왜 하|그걸 왜 하|하지 말라")
TAGS = re.compile(r"<(pasted_content|system-reminder|command-[a-z-]+|local-command-[a-z-]+)[^>]*>.*?</\1[^>]*>", re.S)
CODE = re.compile(r"```.*?```|`[^`\n]*`", re.S)
HANGUL = re.compile(r"[가-힣]")
LATIN = re.compile(r"[A-Za-z]")
SKILL_HEAD = "🍀 팀 스킬"

# 재발 감시: (이름, 감지 키, 고친 날, 관련 이슈). 고친 날 전후로 몇 번 나왔는지 센다
FIXES = [
    ("결과 보고를 영어로 씀", "english", "2026-12-25", "#4 #5"),
    ("스킬을 부르지 않고 머리말만 씀", "head_without_skill", "2026-12-25", "#3"),
]
COUNTERS = ["skill_uses", "sessions", "skill_sessions", "corrected_sessions", "english", "head_without_skill",
            "alerts", "alerts_no_action", "alert_cost"]


def week_of(day):
    """그 날이 든 주의 월요일 (yyyy-mm-dd)"""
    return (day - timedelta(days=day.weekday())).isoformat()


def local_day(ts):
    """ISO 시각(UTC Z 포함) → 이 PC 시간대의 날짜"""
    try:
        t = datetime.fromisoformat(ts.replace("Z", "+00:00"))
    except (ValueError, AttributeError):
        return None
    if t.tzinfo is None:
        t = t.replace(tzinfo=timezone.utc)
    return t.astimezone().date()


def is_english(text):
    """코드를 뺀 글자 중 한글이 20% 미만이고 글자가 80자 이상이면 영어 답변으로 본다"""
    t = CODE.sub(" ", text or "")
    ko, en = len(HANGUL.findall(t)), len(LATIN.findall(t))
    return ko + en >= 80 and ko / (ko + en) < 0.2


def by_kit(first):
    """키트가 뒤에서 띄운 대화: 푸시 자동 리뷰, 자동 감시 분석, eval AI 채점"""
    return first.startswith("이번 푸시의 커밋들을 리뷰해 줘") or first.startswith("[시나리오 요청]") or (
        first.startswith("(현재 시각:") and "아래 알림이 방금 왔다" in first)


# 임시 폴더에서 돈 대화(eval·채점·시험)는 사람의 작업이 아니다. Claude는 폴더 경로의 / 를 - 로 바꿔 이름을 짓는다
TEMP_PROJECT = re.compile(r"kit-eval-|^-private-|^-tmp-|^-var-folders-|-AppData-Local-Temp-|-scratchpad", re.I)


def prompt_text(content):
    """사람이 친 요청 글. 도구 결과만 있는 줄이면 None"""
    if isinstance(content, str):
        return TAGS.sub("", content).strip()
    texts = [c.get("text", "") for c in content if isinstance(c, dict) and c.get("type") == "text"]
    if not texts:
        return None
    return TAGS.sub("", "\n".join(texts)).strip()


def parse_session(path):
    """대화 하나 → {start, turns:[{text, skill}], prompts:[...], skill_at:index} 또는 None"""
    start, prompts, turns, skill_at = None, [], [], None
    cur = None
    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            try:
                e = json.loads(line)
            except ValueError:
                continue
            if not isinstance(e, dict) or e.get("isSidechain"):
                continue
            ts = e.get("timestamp")
            if ts and (start is None or ts < start):
                start = ts
            msg = e.get("message") or {}
            if e.get("type") == "user":
                t = prompt_text(msg.get("content", ""))
                if t is None or e.get("isMeta"):
                    continue
                prompts.append(t)
                cur = {"text": "", "skill": False}
                turns.append(cur)
            elif e.get("type") == "assistant" and cur is not None:
                for c in msg.get("content") or []:
                    if not isinstance(c, dict):
                        continue
                    if c.get("type") == "text" and c.get("text", "").strip():
                        cur["text"] = c["text"]   # 한 차례의 마지막 글이 사람이 읽는 답
                    elif c.get("type") == "tool_use" and c.get("name") == "Skill":
                        cur["skill"] = True
                        if skill_at is None:
                            skill_at = len(prompts)
    if not start or not prompts or by_kit(prompts[0]):
        return None
    return {"start": start, "prompts": prompts, "turns": turns, "skill_at": skill_at}


def empty_week():
    return {k: 0 for k in COUNTERS}


def collect(home, since):
    """(주별 숫자, 재발 감시용 날짜별 숫자 {감지 키: {날짜: 수}})"""
    weeks, days = {}, {key: {} for _, key, _, _ in FIXES}

    def w(day):
        return weeks.setdefault(week_of(day), empty_week())

    def hit(key, day):
        w(day)[key] += 1
        days[key][day.isoformat()] = days[key].get(day.isoformat(), 0) + 1

    usage = os.path.join(home, ".kit", "usage.jsonl")
    if os.path.isfile(usage):
        with open(usage, encoding="utf-8") as f:
            for line in f:
                try:
                    d = local_day(json.loads(line).get("time"))
                except ValueError:
                    continue
                if d and d >= since:
                    w(d)["skill_uses"] += 1

    for path in glob.glob(os.path.join(home, ".claude", "projects", "*", "*.jsonl")):
        if TEMP_PROJECT.search(os.path.basename(os.path.dirname(path))) or os.path.getmtime(path) < datetime.combine(since, datetime.min.time()).timestamp():
            continue
        s = parse_session(path)
        d = s and local_day(s["start"])
        if not d or d < since:
            continue
        row = w(d)
        row["sessions"] += 1
        if s["skill_at"] is not None:
            row["skill_sessions"] += 1
            if any(CORRECTION.search(p) for p in s["prompts"][s["skill_at"]:]):
                row["corrected_sessions"] += 1
        for t in s["turns"]:
            if is_english(t["text"]):
                hit("english", d)
            if t["text"].lstrip().startswith(SKILL_HEAD) and not t["skill"]:
                hit("head_without_skill", d)

    for path in glob.glob(os.path.join(home, ".kit", "alerts", "*.md")):
        m = re.match(r"(\d{8})-", os.path.basename(path))
        if not m:
            continue
        d = datetime.strptime(m.group(1), "%Y%m%d").date()
        if d < since:
            continue
        text = open(path, encoding="utf-8", errors="replace").read()
        row = w(d)
        row["alerts"] += 1
        cost = re.search(r"\$([0-9.]+)", text[:400])
        if cost:
            row["alert_cost"] = round(row["alert_cost"] + float(cost.group(1)), 3)
        grade = re.search(r"^등급:\s*(.+)$", text, re.M)
        if grade and ("불필요" in grade.group(1) or "없음" in grade.group(1)):
            row["alerts_no_action"] += 1
    return weeks, days


def merge(weeks, days, other):
    """다른 PC의 --json ({"weeks": …, "days": …})을 더한다"""
    for wk, row in other.get("weeks", {}).items():
        mine = weeks.setdefault(wk, empty_week())
        for k in COUNTERS:
            mine[k] = round(mine.get(k, 0) + row.get(k, 0), 3)
    for key, by_day in other.get("days", {}).items():
        mine = days.setdefault(key, {})
        for d, n in by_day.items():
            mine[d] = mine.get(d, 0) + n
    return weeks, days


def before_after(by_day, fixed, window=28):
    """(고치기 전 window일 동안 수, 고친 날부터 수, 고친 뒤 지난 날 수)"""
    fx = date.fromisoformat(fixed)
    before = sum(n for d, n in by_day.items() if fx - timedelta(days=window) <= date.fromisoformat(d) < fx)
    after = sum(n for d, n in by_day.items() if date.fromisoformat(d) >= fx)
    return before, after


def releases():
    """{주: [태그]}"""
    try:
        out = subprocess.run(["git", "-C", ROOT, "for-each-ref", "refs/tags", "--format=%(refname:short) %(creatordate:short)"],
                             capture_output=True, text=True, timeout=20).stdout
    except (OSError, subprocess.SubprocessError):
        return {}
    by = {}
    for line in out.splitlines():
        parts = line.split()
        if len(parts) == 2:
            by.setdefault(week_of(date.fromisoformat(parts[1])), []).append(parts[0])
    return by


def issues():
    """gh로 키트 저장소 이슈 목록. 없으면 None"""
    try:
        r = subprocess.run(["gh", "issue", "list", "--state", "all", "-L", "200", "--json", "number,title,createdAt,closedAt"],
                           cwd=ROOT, capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.SubprocessError):
        return None
    if r.returncode != 0:
        return None
    try:
        return sorted(json.loads(r.stdout), key=lambda i: i["number"])
    except ValueError:
        return None


def eval_status():
    rows = []
    for p in sorted(glob.glob(os.path.join(ROOT, "evals", "*", "verified.json"))):
        try:
            d = json.load(open(p, encoding="utf-8"))
        except ValueError:
            continue
        cases = d.get("cases", {})
        rows.append((d.get("skill", os.path.basename(os.path.dirname(p))), sum(1 for c in cases.values() if c.get("passed")),
                     len(cases), max((c.get("date", "") for c in cases.values()), default="")))
    return rows


def pct(a, b):
    return f"{a / b * 100:.0f}%" if b else "-"


def render(weeks, days, tags, iss, evals, today, sources):
    keys = sorted(weeks)
    L = [f"# 키트 개선 기록 ({today})", "",
         f"- 모은 곳: {', '.join(sources)}",
         "- 바로잡은 대화: 팀 스킬을 쓴 대화에서, 스킬을 쓴 뒤 사람이 \"아니\", \"다시 해\"처럼 바로잡은 대화 (kit recap과 같은 기준)",
         "- 영어 답변: 코드를 뺀 글자 중 한글이 20% 미만인 답 (80자 이상) · 머리말만: 🍀 팀 스킬 머리말은 있는데 그 차례에 스킬을 부르지 않은 답",
         "", "## 주별", "",
         "| 주(월요일) | 팀 스킬 사용 | 대화 | 스킬 쓴 대화 | 바로잡은 대화 | 영어 답변 | 머리말만 | 자동 감시 알림 (조치 불필요) | 감시 비용 | 배포 |",
         "|---|---|---|---|---|---|---|---|---|---|"]
    for k in keys:
        r = weeks[k]
        L.append(f"| {k} | {r['skill_uses']} | {r['sessions']} | {r['skill_sessions']} | {r['corrected_sessions']} "
                 f"({pct(r['corrected_sessions'], r['skill_sessions'])}) | {r['english']} | {r['head_without_skill']} | "
                 f"{r['alerts']} ({r['alerts_no_action']}) | ${r['alert_cost']:.2f} | {len(tags.get(k, []))} |")

    L += ["", "## 재발 감시 (고친 뒤 다시 나는지)", "",
          "| 고친 오류 | 관련 이슈 | 고친 날 | 고치기 전 28일 | 고친 날부터 | 고친 뒤 지난 날 |", "|---|---|---|---|---|---|"]
    for name, key, fixed, refs in FIXES:
        before, after = before_after(days.get(key, {}), fixed)
        passed = (today - date.fromisoformat(fixed)).days + 1
        L.append(f"| {name} | {refs} | {fixed} | {before} | {after} | {passed}일 |")
    L.append("")
    L.append("고친 날 당일부터 \"고친 뒤\"로 센다 (새 AI 세션부터 적용되므로 당일 앞부분이 섞일 수 있다). 고친 뒤가 2주보다 짧으면 아직 판단하기 이르다.")

    if iss is not None:
        L += ["", "## 제출된 오류 → 수정", "", "| 이슈 | 제목 | 제출 | 닫음 | 걸린 날 |", "|---|---|---|---|---|"]
        days = []
        for i in iss:
            opened = i["createdAt"][:10]
            closed = (i.get("closedAt") or "")[:10]
            n = (date.fromisoformat(closed) - date.fromisoformat(opened)).days if closed else None
            if n is not None:
                days.append(n)
            title = i["title"].replace("|", "/")
            L.append(f"| #{i['number']} | {title[:60]} | {opened} | {closed or '열림'} | {n if n is not None else '-'} |")
        L.append("")
        L.append(f"제출 {len(iss)}건 · 해결 {len(days)}건 · 평균 {sum(days) / len(days):.1f}일" if days else f"제출 {len(iss)}건 · 해결 0건")

    if evals:
        L += ["", "## 스킬 검증 (eval 시나리오)", "", "| 스킬 | 통과 | 마지막 검증 |", "|---|---|---|"]
        L += [f"| {s} | {p}/{n} | {d} |" for s, p, n, d in evals]
        L.append("")
        L.append(f"합계 {sum(e[1] for e in evals)}/{sum(e[2] for e in evals)}")

    L += ["", "## 한계", "",
          "- 이 PC 기록만 센다. 다른 PC(Windows 등)는 그 PC에서 --json으로 뽑아 --merge로 합친다",
          "- 바로잡은 대화는 말투로 센 것이라, 단순한 요청 변경도 섞일 수 있다",
          "- 영어 답변은 영어 로그·문서를 인용한 답도 섞일 수 있다"]
    return "\n".join(L) + "\n"


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--weeks", type=int, default=8, help="몇 주 전부터 셀지 (기본 8)")
    p.add_argument("--out", help="표를 쓸 파일 (기본 out/progress-<날짜>.md)")
    p.add_argument("--json", help="주별 숫자를 이 파일에도 쓴다 (다른 PC와 합칠 때)")
    p.add_argument("--merge", action="append", default=[], help="다른 PC에서 만든 --json 파일 (여러 번 가능)")
    p.add_argument("--home", default=os.path.expanduser("~"), help=argparse.SUPPRESS)
    p.add_argument("--no-github", action="store_true", help="GitHub 이슈를 읽지 않음")
    args = p.parse_args()

    today = date.today()
    since = today - timedelta(weeks=args.weeks)
    weeks, days = collect(args.home, since)
    sources = ["이 PC"]
    if args.json:
        os.makedirs(os.path.dirname(os.path.abspath(args.json)), exist_ok=True)
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump({"weeks": weeks, "days": days}, f, ensure_ascii=False, indent=1, sort_keys=True)
    for m in args.merge:
        weeks, days = merge(weeks, days, json.load(open(m, encoding="utf-8")))
        sources.append(os.path.basename(m))
    out = args.out or os.path.join(ROOT, "out", f"progress-{today:%Y%m%d}.md")
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    text = render(weeks, days, releases(), None if args.no_github else issues(), eval_status(), today, sources)
    with open(out, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"개선 기록: {out} (주 {len(weeks)}개)")


if __name__ == "__main__":
    sys.exit(main())
