#!/usr/bin/env python3
"""README 검증 결과 표의 개수가 저장소의 실제 개수와 같은지 검사한다."""
import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]


def check(root):
    readme = (root / "README.md").read_text(encoding="utf-8")
    evals = root / "evals"
    skills = sum(path.is_file() for path in (root / "kit" / "skills").glob("*/SKILL.md"))
    scenarios = sum(path.is_file() for path in evals.glob("*/scenarios/*/case.json"))
    triggers = json.loads((evals / "triggers.json").read_text(encoding="utf-8"))["cases"]
    trigger_skill = sum(1 for case in triggers if case.get("expect"))
    trigger_none = len(triggers) - trigger_skill
    grader_cases = 0
    for path in sorted(evals.glob("*/grader-tests/expected.json")):
        grader_cases += len(json.loads(path.read_text(encoding="utf-8"))["tests"])

    checks = [
        ("스킬", "시나리오 통과", r"(\d[\d,]*)\s*개\s*스킬", skills),
        ("시나리오", "시나리오 통과", r"시나리오\s*(\d[\d,]*)\s*개", scenarios),
        ("채점기 답변", "채점기가 틀린 답을 걸러 내는지", r"답\s*(\d[\d,]*)\s*개", grader_cases),
        ("채점기 판정 일치 답변", "채점기가 틀린 답을 걸러 내는지",
         r"(\d[\d,]*)\s*개\s*모두\s*사람 판정", grader_cases),
        # 통과 수는 AI 실행 결과라 여기서 못 본다. 분모(요청 수)가 evals/triggers.json과 같은지만 본다
        ("트리거 요청", "평소 말투로 요청해도 맞는 스킬을 고르는지", r"\d+\s*/\s*(\d+)\s*,", trigger_skill),
        ("스킬 불필요 요청", "평소 말투로 요청해도 맞는 스킬을 고르는지", r"잘못 부름\s*\d+\s*/\s*(\d+)", trigger_none),
    ]
    failures = 0
    for label, row, pattern, actual in checks:
        cells = re.findall(rf"^\|\s*{re.escape(row)}\s*\|([^|]*)\|\s*$", readme, re.M)
        counts = re.findall(pattern, cells[0].replace("*", "")) if len(cells) == 1 else []
        if len(counts) != 1:
            print(f"실패 {label}: README.md의 '{row}' 행에서 개수를 하나만 찾을 수 있어야 합니다")
            failures += 1
            continue
        documented = int(counts[0].replace(",", ""))
        if documented != actual:
            print(f"실패 {label}: README.md {documented}개, 실제 {actual}개")
            failures += 1
        else:
            print(f"통과 {label}: {actual}개")
    return failures


def main():
    try:
        failures = check(ROOT)
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"실패: 집계 자료를 읽을 수 없습니다 ({error})", file=sys.stderr)
        return 1
    return int(failures > 0)


if __name__ == "__main__":
    sys.exit(main())
