"""CHANGELOG.md 에서 한 버전의 절 본문만 꺼낸다 (GitHub Release 설명용).
  python3 tools/ci/changelog_section.py v0.37.0
"""
import re
import sys
from pathlib import Path

tag = sys.argv[1]
text = Path(__file__).resolve().parents[2].joinpath("CHANGELOG.md").read_text(encoding="utf-8")
m = re.search(rf"^## {re.escape(tag)}\b[^\n]*\n(.*?)(?=^## v|\Z)", text, re.S | re.M)
if not m:
    sys.exit(f"CHANGELOG.md 에 '## {tag}' 절이 없습니다")
print(m.group(1).strip())
