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
