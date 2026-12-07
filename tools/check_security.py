#!/usr/bin/env python3
"""저장소 보안 검사. PR마다 CI가 돌리고, 배포 전(tools/release.sh)에도 돈다.

1. 비밀값: 커밋된 파일(git ls-files)에 실제 토큰·키처럼 생긴 문자열이 있는지 (시나리오 fixture 포함)
2. 위험 명령: 팀원 PC에서 실행되는 스킬 스크립트(kit/skills/*/scripts/)에 삭제·외부 실행·DB 쓰기 명령이 있는지
3. 링크: 저장소 밖을 가리키는 심볼릭 링크가 있는지 (스킬에 ~/.ssh 같은 곳을 가리키는 링크를 넣는 공격 방지)
4. 실행 권한: 스크립트 폴더·설치 스크립트가 아닌데 실행 권한이 붙은 파일

일부러 둔 줄(예: 막을 명령 목록, 가짜 비밀번호)은 그 줄 끝에 `kit-allow: <이유>`를 적으면 넘어간다.
사용: python3 tools/check_security.py   (문제가 있으면 종료 코드 1)
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ALLOW = re.compile(r"kit-allow:\s*\S")

SECRETS = [
    ("AWS 액세스 키", re.compile(r"\b(AKIA|ASIA)[0-9A-Z]{16}\b")),
    ("개인 키", re.compile(r"-----BEGIN (RSA |EC |OPENSSH |DSA |PGP )?PRIVATE KEY")),
    ("GitHub 토큰", re.compile(r"\b(ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36}\b|\bgithub_pat_[A-Za-z0-9_]{50,}")),
    ("Anthropic 키", re.compile(r"\bsk-ant-[A-Za-z0-9_-]{20,}")),
    ("OpenAI 키", re.compile(r"\bsk-(proj-)?[A-Za-z0-9]{32,}")),
    ("Slack 토큰", re.compile(r"\bxox[abprs]-[A-Za-z0-9-]{10,}")),
    ("Slack 웹훅", re.compile(r"hooks\.slack\.com/services/T[A-Z0-9]+/B[A-Z0-9]+/[A-Za-z0-9]+")),
    ("Google API 키", re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b")),
    ("JWT", re.compile(r"\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}")),
    ("접속 주소 속 비밀번호", re.compile(r"\b[a-z][a-z0-9+.-]*://[^/\s:@'\"]+:[^/\s@'\"]{6,}@[^\s'\"]+")),
]

DANGER = [
    ("파일 삭제", re.compile(r"\brm\s+-[a-zA-Z]*[rf]")),
    ("내려받아 바로 실행", re.compile(r"(curl|wget)\b[^|\n]*\|\s*(ba|z)?sh\b")),
    ("외부 전송", re.compile(r"\b(curl|wget)\b.*\s(-d|--data|-F|--upload-file|-T)\b")),
    ("관리자 권한", re.compile(r"\bsudo\b")),
    ("권한 전부 열기", re.compile(r"chmod\s+(-R\s+)?777")),
    ("숨긴 코드 실행", re.compile(r"base64\s+(-d|--decode)[^|\n]*\|\s*(ba)?sh|\beval\s+\"?\$\(")),
    ("DB 쓰기·스키마 변경", re.compile(r"\b(DROP|TRUNCATE|ALTER)\s+(TABLE|DATABASE|INDEX)\b|\bDELETE\s+FROM\b|\bUPDATE\s+\w+\s+SET\b|\bINSERT\s+INTO\b", re.I)),
    ("git 푸시·되돌리기", re.compile(r"\bgit\s+(push|reset\s+--hard)\b")),
]

BINARY = (".jar", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".zip", ".gz", ".pdf", ".woff", ".woff2")
EXEC_OK = re.compile(r"(^|/)(scripts|tools|bin)/|(^|/)gradlew$|^(install\.sh|get\.sh|cli/kit)$|\.sh$")


def tracked():
    out = subprocess.run(["git", "ls-files", "-s", "-z"], cwd=ROOT, capture_output=True, check=True).stdout
    for rec in out.split(b"\0"):
        if rec:
            meta, path = rec.split(b"\t", 1)
            yield meta.split()[0].decode(), path.decode("utf-8")


def read(path):
    try:
        with open(os.path.join(ROOT, path), encoding="utf-8") as f:
            return f.read().splitlines()
    except (UnicodeDecodeError, FileNotFoundError, IsADirectoryError):
        return None


def main():
    problems, allowed = [], []
    files = list(tracked())
    for mode, path in files:
        full = os.path.join(ROOT, path)
        if mode == "120000":
            dest = os.path.realpath(full)
            if not (dest + os.sep).startswith(os.path.realpath(ROOT) + os.sep):
                problems.append(f"링크  {path} → 저장소 밖({os.readlink(full)})을 가리킵니다")
            continue
        if mode == "100755" and not EXEC_OK.search(path):
            problems.append(f"권한  {path}: 스크립트가 아닌데 실행 권한이 있습니다 (git update-index --chmod=-x)")
        if path.lower().endswith(BINARY) or path == "tools/check_security.py":
            continue
        lines = read(path)
        if lines is None:
            continue
        script = re.match(r"kit/skills/[^/]+/scripts/", path) is not None
        for no, line in enumerate(lines, 1):
            if ALLOW.search(line):
                if any(rx.search(line) for _, rx in SECRETS + (DANGER if script else [])):
                    allowed.append(f"  {path}:{no}: {line.strip()[:110]}")
                continue
            for name, rx in SECRETS:
                if rx.search(line):
                    problems.append(f"비밀값 {path}:{no}: {name}처럼 보입니다. 가짜 값이면 줄 끝에 'kit-allow: 가짜 값'")
            if script:
                for name, rx in DANGER:
                    if rx.search(line):
                        problems.append(f"위험  {path}:{no}: {name} — {line.strip()[:100]}")
    if allowed:   # 리뷰어가 이유를 확인할 수 있게 넘어간 줄을 항상 보여 준다
        print(f"kit-allow 로 넘어간 줄 {len(allowed)}개:")
        print("\n".join(allowed))
    skills = sum(1 for _, p in files if re.match(r"kit/skills/[^/]+/scripts/", p))
    if problems:
        print("\n".join(problems))
        print(f"\n보안 검사: 파일 {len(files)}개(스킬 스크립트 {skills}개) 중 문제 {len(problems)}건")
        print("일부러 둔 줄이면 줄 끝에 'kit-allow: <이유>'를 적고, 리뷰어가 그 이유를 확인합니다")
        sys.exit(1)
    print(f"보안 검사: 파일 {len(files)}개(스킬 스크립트 {skills}개) · 문제 0건")


if __name__ == "__main__":
    main()
