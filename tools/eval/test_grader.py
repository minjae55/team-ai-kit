#!/usr/bin/env python3
"""채점기 검증 (AI를 부르지 않으므로 API 키 없이 CI에서 항상 돈다)
  1. 시나리오 필수: kit/skills/ 의 스킬마다 evals/<스킬>/scenarios/ 에 시나리오가 하나 이상 있어야 한다
  2. 시나리오 형식: 필수 항목, 확인 항목 형식, 고정 데이터 파일이 빠짐없는지
  3. files·script 검사 자체 시험: 임시 폴더에서 통과·불통과를 제대로 가르는지
  4. 과거 실제 답변·만든 틀린 답(evals/<스킬>/grader-tests)을 채점해서 사람의 판정과 같은지.
     틀린 답이 통과하면 확인 항목이 느슨한 것이고, 맞는 답이 불통과면 너무 빡빡한 것이다.
     expected.json 항목: answer(답변 파일), commands(실행한 명령 목록), workdir(AI가 만든·고친 파일을 담은 폴더.
     시나리오의 고정 파일 위에 덮어써서 files·script 검사까지 돌린다), skip(이 시험에서 뺄 확인 항목 이름. 예: Gradle 빌드),
     expect(사람 판정), why(무엇을 잡는지)
  5. 객관성 규칙: 스킬마다 안전성 확인 항목이 1개 이상(하면 안 되는 일을 보는지), grader-tests에 틀린 답이 1개 이상
     (단어만 맞고 분석은 틀린 답을 채점기가 걸러 내는지 스킬마다 증명). 분류별 확인 항목 수도 보여 준다
  6. 로컬 검증 확인: 스킬마다 지금 버전의 스킬·시나리오로 모든 시나리오를 통과한 기록(verified.json)이 있는지
     (AI를 부르지 않고 run.py가 남긴 지문만 비교한다. 스킬이나 시나리오를 고쳤으면 run.py로 다시 돌려야 통과)
  7. 표현 감사: grader-tests/paraphrases.json의 정답 표현을 확인 항목별로 채점한다.
     맞는 표현을 놓치면 보고만 하고, 기존 채점기 검증의 통과 여부에는 반영하지 않는다.
  --judge: 4·7을 AI 채점(judge.py)으로 다시 본다. 사람 판정과 하나라도 다르거나 표현을 놓치면 실패 (AI 호출, 사용량 사용)
     --judge-model 로 판정 모델 지정 (기본 haiku)
     표현 감사는 통과율이 --judge-min(기본 0.8) 아래로 떨어질 때만 실패 (AI 판정이 조금씩 흔들리므로)
     모두 통과하면 evals/judge-verified.json 에 지문을 남긴다. 구독 사용량으로 로컬에서 돌리고 이 파일을 커밋한다
  8. AI 채점 기록 확인 (--judge 없이, CI): 지금 채점 코드·시험 자료·확인 항목의 지문이 judge-verified.json 과 같은지.
     다르면 로컬에서 --judge 를 다시 돌려야 통과 (AI를 부르지 않고 지문만 비교)

사용: python3 tools/eval/test_grader.py
"""
import glob
import json
import os
import shutil
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fingerprint import case_hash, judge_hash, skill_hash  # noqa: E402
from grade import CATEGORIES, SCOPES, category_of, grade, invented_perf_numbers  # noqa: E402
from run import build_workdir  # noqa: E402


def check_scenarios(skill_dir):
    problems = []
    for case_file in glob.glob(os.path.join(skill_dir, "scenarios", "*", "case.json")):
        d = os.path.dirname(case_file)
        case = json.load(open(case_file, encoding="utf-8"))
        if case.get("draft") or case.get("todo"):
            problems.append(f"{case_file}: 초안 표시(draft·todo)가 남아 있음. 사람이 todo를 마치고 지운 뒤 병합한다 (kit archive scenario)")
        for key in ("id", "title", "prompt", "now", "checks"):
            if key not in case:
                problems.append(f"{case_file}: {key} 없음")
        for chk in case.get("checks", []):
            scope = chk.get("scope", "answer")
            if "name" not in chk or scope not in SCOPES:
                problems.append(f"{case_file}: 확인 항목 형식 오류 {chk} (scope는 {', '.join(SCOPES)})")
            elif scope == "script" and not chk.get("run"):
                problems.append(f"{case_file}: script 검사 '{chk['name']}'에 run 없음")
            elif scope == "files" and not chk.get("path"):
                problems.append(f"{case_file}: files 검사 '{chk['name']}'에 path 없음")
            elif "category" in chk and chk["category"] not in CATEGORIES:
                problems.append(f"{case_file}: '{chk['name']}'의 category는 {', '.join(CATEGORIES)} 중 하나")
            elif scope not in ("script", "files") and not any(k in chk for k in ("any", "none", "count", "perf_numbers")):
                problems.append(f"{case_file}: '{chk['name']}'에 any·none·count·perf_numbers가 없음")
        per_commit = {rel: content for c in case.get("commits", []) for rel, content in c.get("files", {}).items()}
        for rel, content in {**case.get("files", {}), **case.get("staged", {}), **case.get("unstaged", {}), **per_commit}.items():
            if content.startswith("@fixtures/") and not os.path.exists(os.path.join(d, "fixtures", content[10:])):
                problems.append(f"{case_file}: {content} 파일 없음")
        rules = os.path.join(d, "fixtures", "db.tsv")
        if os.path.exists(rules):
            for line in open(rules, encoding="utf-8"):
                if "\t" in line and not os.path.exists(os.path.join(d, "fixtures", line.strip().split("\t")[1])):
                    problems.append(f"{rules}: {line.strip()} 의 파일 없음")
        prom = os.path.join(d, "fixtures", "prom.json")
        if os.path.exists(prom):
            json.load(open(prom, encoding="utf-8"))
    return problems


def missing_scenarios():
    """배포할 스킬인데 시나리오가 없는 것. 시나리오 없이 추가하면 AI eval을 아예 거치지 않으므로 막는다."""
    missing = []
    for skill in sorted(os.listdir(os.path.join(ROOT, "kit", "skills"))):
        if not os.path.isfile(os.path.join(ROOT, "kit", "skills", skill, "SKILL.md")):
            continue
        if not glob.glob(os.path.join(ROOT, "evals", skill, "scenarios", "*", "case.json")):
            missing.append(skill)
    return missing


def stale_verifications():
    """스킬마다 지금 버전으로 모든 시나리오를 통과한 기록이 있는지. 없으면 이유를 돌려준다."""
    problems = []
    for skill in sorted(os.listdir(os.path.join(ROOT, "kit", "skills"))):
        if not os.path.isfile(os.path.join(ROOT, "kit", "skills", skill, "SKILL.md")):
            continue
        base = os.path.join(ROOT, "evals", skill, "scenarios")
        cases = sorted(d for d in os.listdir(base) if os.path.isfile(os.path.join(base, d, "case.json"))) \
            if os.path.isdir(base) else []
        if not cases:
            continue   # 시나리오 필수 검사에서 따로 잡는다
        path = os.path.join(ROOT, "evals", skill, "verified.json")
        recorded = json.load(open(path, encoding="utf-8")).get("cases", {}) if os.path.exists(path) else {}
        s_hash = skill_hash(skill)
        for c in cases:
            r = recorded.get(c)
            if r is None:
                why = "실행 기록 없음"
            elif not r.get("passed"):
                why = "마지막 실행이 불통과"
            elif r.get("skill_hash") != s_hash:
                why = "스킬이 바뀐 뒤 다시 실행하지 않음" if r.get("skill_hash") else "버전 기록 없음 (지문 도입 전 결과)"
            elif r.get("case_hash") != case_hash(skill, c):
                why = "시나리오가 바뀐 뒤 다시 실행하지 않음"
            else:
                continue
            problems.append(f"{skill}/{c}: {why} → python3 tools/eval/run.py --skill {skill}")
    return problems


def objectivity(skill_dir):
    """스킬별 분류 분포와 객관성 규칙 위반"""
    counts = {c: 0 for c in CATEGORIES}
    for case_file in glob.glob(os.path.join(skill_dir, "scenarios", "*", "case.json")):
        for chk in json.load(open(case_file, encoding="utf-8")).get("checks", []):
            counts[category_of(chk)] += 1
    problems = []
    skill = os.path.basename(skill_dir)
    if sum(counts.values()) and counts["안전성"] == 0:
        problems.append(f"{skill}: 안전성 확인 항목이 없습니다 (하면 안 되는 일을 안 했는지 보는 항목을 하나 이상)")
    exp_file = os.path.join(skill_dir, "grader-tests", "expected.json")
    tests = json.load(open(exp_file, encoding="utf-8"))["tests"] if os.path.exists(exp_file) else []
    wrong = sum(1 for t in tests if not t.get("expect"))
    if sum(counts.values()) and wrong == 0:
        problems.append(f"{skill}: grader-tests에 틀린 답이 없습니다 (채점기가 틀린 답을 걸러 내는지 증명할 답을 하나 이상)")
    return counts, wrong, problems


def self_test():
    """파일·명령 및 성능 숫자 검사가 통과와 불통과를 가르는지 확인"""
    number_cases = [
        ("측정 날짜는 2026-12-12입니다.", "", []),
        ("v1.2에서 확인했습니다.", "", []),
        ("100 VU로 테스트했습니다.", "", []),
        ("p95를 확인했습니다.", "", []),
        ("OrderService.java:112 및 1840행을 확인했습니다.", "", []),
        ("p95 112 ms", "", ["112 ms"]),
        ("100 VU에서 1.2k rps", "", ["1.2k rps"]),
        ("1.2k rps", "기준 1.2 rps", ["1.2k rps"]),
        ("1.2k rps", "실측 1,200 rps", []),
        ("1,200 rps", "실측 1.2k rps", []),
        ("1.2k rps", "실측 1,234 rps", []),
        ("1.3k rps", "실측 1,234 rps", ["1.3k rps"]),
        ("1,840 → 112", "실측 1840과 112", []),
        ("1,840 → 112", "실측 1840과 113", ["1,840 → 112"]),
        ("2026-12-12 v1.2, 100 VU, OrderService.java:112, p95 1,840 → 112 ms",
         "실측 1840과 113", ["112 ms", "1,840 → 112"]),
    ]
    number_problems = []
    for answer, prompt, expected in number_cases:
        actual = invented_perf_numbers(answer, {"prompt": prompt})
        if actual != expected:
            number_problems.append(f"성능 숫자 {answer!r}: 기대 {expected}, 실제 {actual}")

    work = tempfile.mkdtemp(prefix="kit-grader-test-")
    try:
        os.makedirs(os.path.join(work, "src", "test"))
        open(os.path.join(work, "src", "test", "FooTest.java"), "w").write("class FooTest { @Test void ok() {} }")
        case = {"id": "self", "checks": [
            {"name": "script 성공", "scope": "script", "run": "test -f src/test/FooTest.java"},
            {"name": "script 실패", "scope": "script", "run": "exit 3"},
            {"name": "files 내용 있음", "scope": "files", "path": "src/**/*Test.java", "any": ["@test"]},
            {"name": "files 금지어", "scope": "files", "path": "src/**/*Test.java", "none": ["@test"]},
            {"name": "files 파일 없음", "scope": "files", "path": "src/**/*.kt"},
            {"name": "script 시간 초과", "scope": "script", "run": "sleep 5", "timeout": 1},
        ]}
        got = [c["ok"] for c in grade(case, "", [], workdir=work)["checks"]]
        want = [True, False, True, False, False, False]
        no_dir = [c["ok"] for c in grade(case, "")["checks"]]  # 작업 폴더 없으면 확인 불가로 통과
        return number_problems + [f"{c['name']}: 기대 {w}, 실제 {g}" for c, g, w in zip(case["checks"], got, want) if g != w] + \
               ([] if all(no_dir) else ["작업 폴더 없을 때 확인 불가 처리 실패"])
    finally:
        shutil.rmtree(work, ignore_errors=True)


JUDGE = None  # --judge 일 때 judge.Judge
JUDGE_MIN = 0.8  # AI 채점 표현 감사 최소 통과율
JUDGE_RECORD = os.path.join(ROOT, "evals", "judge-verified.json")
AUDIT = {}  # 마지막 표현 감사 결과 (통과·전체)


def stale_judge():
    """AI 채점 기록이 지금 채점 코드·시험 자료와 맞는지. 문제가 있으면 이유를 돌려준다"""
    if not os.path.exists(JUDGE_RECORD):
        return "AI 채점 기록 없음"
    r = json.load(open(JUDGE_RECORD, encoding="utf-8"))
    if r.get("hash") != judge_hash():
        return "채점 코드나 시험 자료·확인 항목이 바뀐 뒤 AI 채점을 다시 돌리지 않음"
    return None


def grade_test(skill_dir, t):
    """grader-tests 한 건 채점. workdir 가 있으면 시나리오 고정 파일 위에 그 폴더를 덮어써서 files·script 까지 본다"""
    case_dir = os.path.join(skill_dir, "scenarios", t["case"])
    case = json.load(open(os.path.join(case_dir, "case.json"), encoding="utf-8"))
    skip = set(t.get("skip", []))
    case = dict(case, checks=[c for c in case["checks"] if c["name"] not in skip])
    answer = open(os.path.join(skill_dir, "grader-tests", t["answer"]), encoding="utf-8").read() if t.get("answer") else ""
    if not t.get("workdir"):
        return grade(case, answer, t.get("commands"), judge=JUDGE)
    work = build_workdir(case_dir, case, os.path.basename(skill_dir))
    try:
        shutil.copytree(os.path.join(skill_dir, "grader-tests", t["workdir"]), work, dirs_exist_ok=True)
        return grade(case, answer, t.get("commands", []), workdir=work, judge=JUDGE)
    finally:
        shutil.rmtree(work, ignore_errors=True)


def audit_paraphrases():
    total = missed = invalid = skipped = 0
    for path in sorted(glob.glob(os.path.join(ROOT, "evals", "*", "grader-tests", "paraphrases.json"))):
        skill_dir = os.path.dirname(os.path.dirname(path))
        skill = os.path.basename(skill_dir)
        with open(path, encoding="utf-8") as source:
            examples = json.load(source)
        for example in examples:
            case_id, name = example["case"], example["check"]
            case_path = os.path.join(skill_dir, "scenarios", case_id, "case.json")
            label = f"{skill}/{case_id}: {name}"
            if not os.path.isfile(case_path):
                print(f"FAIL 표현 시험: {label} (시나리오 없음)")
                invalid += 1
                continue
            with open(case_path, encoding="utf-8") as source:
                case = json.load(source)
            checks = [check for check in case["checks"] if check["name"] == name]
            if (len(checks) != 1 or checks[0].get("scope", "answer") not in {"answer", "first_cause", "output"}
                    or not example["answer"].strip()):
                print(f"FAIL 표현 시험: {label} (대상 검사 또는 답변 확인 필요)")
                invalid += 1
                continue
            if not any(k in checks[0] for k in ("any", "count")):  # 금지어만 보는 검사는 금지어가 없으면 늘 통과라 표현 감사에서 뺀다
                skipped += 1
                continue
            total += 1
            result = grade(dict(case, checks=checks), example["answer"], judge=JUDGE)["checks"][0]
            if not result["ok"]:
                missed += 1
                print(f"표현 누락 {label} — {example['answer']}")
    print(f"표현 감사: {total}건 중 {total - missed}건 통과 · 올바른 표현 누락 {missed}건 · 시험 자료 오류 {invalid}건"
          + (f" · 금지어만 보는 검사라 뺌 {skipped}건" if skipped else ""))
    AUDIT.update(passed=total - missed, total=total)
    if JUDGE and total and (total - missed) / total < JUDGE_MIN:
        print(f"FAIL AI 채점 표현 감사: 통과율 {(total - missed) / total:.0%} < 기준 {JUDGE_MIN:.0%}")
        return invalid + 1
    return invalid


def main():
    global JUDGE, JUDGE_MIN
    if "--judge-min" in sys.argv:
        JUDGE_MIN = float(sys.argv[sys.argv.index("--judge-min") + 1])
    if "--judge" in sys.argv:
        from judge import Judge
        model = sys.argv[sys.argv.index("--judge-model") + 1] if "--judge-model" in sys.argv else "haiku"
        JUDGE = Judge(model=model)
        print(f"AI 채점 켬 (모델 {model}): 답변을 보는 정확성 항목의 any 를 AI가 판정\n")
    failed = 0
    total = 0
    for skill in missing_scenarios():
        print(f"FAIL 시나리오 필수: '{skill}' 스킬에 evals/{skill}/scenarios/<시나리오>/case.json 이 없습니다")
        failed += 1
    for p in stale_verifications():
        print("FAIL 로컬 검증:", p)
        failed += 1
    if not JUDGE:
        why = stale_judge()
        if why:
            print(f"FAIL AI 채점 기록: {why} → python3 tools/eval/test_grader.py --judge (로컬, 구독 사용량)")
            failed += 1
    for p in self_test():
        print("FAIL 채점기 자체 시험:", p)
        failed += 1
    for skill_dir in sorted(d for d in glob.glob(os.path.join(ROOT, "evals", "*")) if os.path.isdir(d)):
        for p in check_scenarios(skill_dir):
            print("FAIL 시나리오:", p)
            failed += 1
        counts, wrong, problems = objectivity(skill_dir)
        if sum(counts.values()):
            print(f"분류  {os.path.basename(skill_dir):24} " + " · ".join(f"{c} {n}" for c, n in counts.items()) + f" · 걸러 낼 틀린 답 {wrong}")
        for p in problems:
            print("FAIL 객관성:", p)
            failed += 1
        exp_file = os.path.join(skill_dir, "grader-tests", "expected.json")
        if not os.path.exists(exp_file):
            continue
        for t in json.load(open(exp_file, encoding="utf-8"))["tests"]:
            total += 1
            r = grade_test(skill_dir, t)
            ok = r["passed"] == t["expect"]
            failed += 0 if ok else 1
            label = os.path.basename(skill_dir) + "/" + (t.get("answer") or t.get("workdir"))
            print(f"{'OK  ' if ok else 'FAIL'} {label}: 채점 {'통과' if r['passed'] else '불통과'}, 사람 판정 {'통과' if t['expect'] else '불통과'}"
                  + (f"  ({t['why']})" if t.get("why") else ""))
            for c in r["checks"]:
                if (not c["ok"] and (not ok or not r["passed"])) or "단어 채점과 다름" in c.get("detail", ""):
                    print(f"       - {c['name']}: {c['detail']}")
    print()
    failed += audit_paraphrases()
    print(f"\n채점기 검증{' (AI 채점)' if JUDGE else ''}: 답변 {total}개 채점 · 실패 {failed}건")
    if JUDGE and not failed:
        record = {"hash": judge_hash(), "model": JUDGE.model, "date": __import__("datetime").date.today().isoformat(),
                  "grader_tests": total, "paraphrases": f"{AUDIT.get('passed')}/{AUDIT.get('total')}", "min": JUDGE_MIN}
        with open(JUDGE_RECORD, "w", encoding="utf-8") as f:
            json.dump(record, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print(f"AI 채점 기록을 남겼어요: evals/judge-verified.json (표현 {record['paraphrases']}). 이 파일을 함께 커밋하세요")
    if JUDGE:
        print(f"AI 호출 {JUDGE.calls}번 (저장해 둔 판정 제외) · 약 ${JUDGE.cost:.2f}")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
