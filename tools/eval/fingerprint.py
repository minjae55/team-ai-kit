"""스킬·시나리오 지문(해시). 로컬 AI eval이 verified.json에 "어떤 버전을 시험했는지" 남기고,
CI(test_grader.py)가 지금 파일과 비교해 "고친 뒤 다시 안 돌림"을 AI 호출 없이 잡아낸다.

- 스킬 지문: kit/skills/<스킬>/ 아래 모든 파일 (SKILL.md, scripts, references)
- 시나리오 지문: evals/<스킬>/scenarios/<시나리오>/ 아래 모든 파일 (case.json, fixtures)
- 줄 끝(CRLF/LF)은 같게 보고, 캐시·OS가 만드는 파일은 뺀다
"""
import hashlib
import os

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SKIP_DIRS = {"__pycache__", ".pytest_cache", ".gradle", "build"}
SKIP_FILES = {".DS_Store", "Thumbs.db"}


def _dir_hash(base: str) -> str:
    h = hashlib.sha256()
    for dirpath, dirnames, filenames in os.walk(base):
        dirnames[:] = sorted(d for d in dirnames if d not in SKIP_DIRS)
        for name in sorted(filenames):
            if name in SKIP_FILES or name.endswith(".pyc"):
                continue
            path = os.path.join(dirpath, name)
            rel = os.path.relpath(path, base).replace(os.sep, "/")
            data = open(path, "rb").read().replace(b"\r\n", b"\n")
            h.update(rel.encode("utf-8") + b"\0" + hashlib.sha256(data).digest())
    return h.hexdigest()[:16]


def skill_hash(skill: str) -> str:
    return _dir_hash(os.path.join(ROOT, "kit", "skills", skill))


def case_hash(skill: str, case: str) -> str:
    return _dir_hash(os.path.join(ROOT, "evals", skill, "scenarios", case))


def judge_hash() -> str:
    """AI 채점 지문: 채점 코드(judge.py, grade.py) + 시험 자료(evals/*/grader-tests) + 확인 항목(evals/*/scenarios/*/case.json).
    이 중 하나라도 바뀌면 로컬에서 test_grader.py --judge 를 다시 돌려 기록을 새로 남겨야 CI가 통과한다."""
    h = hashlib.sha256()
    parts = [os.path.join(ROOT, "tools", "eval", f) for f in ("judge.py", "grade.py")]
    evals = os.path.join(ROOT, "evals")
    for skill in sorted(os.listdir(evals)):
        parts.append(os.path.join(evals, skill, "grader-tests"))
        scen = os.path.join(evals, skill, "scenarios")
        if os.path.isdir(scen):
            parts += [os.path.join(scen, c, "case.json") for c in sorted(os.listdir(scen))]
    for p in parts:
        if os.path.isdir(p):
            digest = _dir_hash(p).encode()
        elif os.path.isfile(p):
            digest = hashlib.sha256(open(p, "rb").read().replace(b"\r\n", b"\n")).digest()
        else:
            continue
        h.update(os.path.relpath(p, ROOT).replace(os.sep, "/").encode("utf-8") + b"\0" + digest)
    return h.hexdigest()[:16]
