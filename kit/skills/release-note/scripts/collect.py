#!/usr/bin/env python3
"""릴리스 노트 재료 모으기와 초안 검사 (읽기만 한다. 태그·커밋·푸시·릴리스 생성은 하지 않는다)

  python3 collect.py                      # 마지막 태그 이후 커밋을 모아 분류해 보여 준다
  python3 collect.py --from v1.2.0        # 범위 시작을 직접 정한다 (태그·커밋)
  python3 collect.py --to v1.3.0          # 범위 끝 (기본 HEAD)
  python3 collect.py --gh                 # PR 번호가 있으면 gh 로 PR 제목·본문·라벨도 읽는다 (gh 로그인 필요, 없으면 건너뜀)
  python3 collect.py --json               # 사람이 읽는 형식 대신 JSON
  python3 collect.py --check - <<'DRAFT'  # 초안 검사 (- 는 표준 입력. 파일이면 경로). 초안을 저장소에 파일로 만들지 않으려고 표준 입력을 쓴다
  python3 collect.py --check draft.md     # 초안 검사: 범위의 커밋이 모두 초안에 있는지, 초안의 해시·PR 번호가 범위에 실제로 있는지

검사 규칙: 커밋은 초안에 짧은 해시(앞 7자)나 그 커밋의 PR 번호(#12)가 있으면 "들어감"으로 본다.
일부러 뺀 커밋도 초안의 "제외" 목록에 해시를 적어야 한다 (말없이 빠진 커밋을 찾으려고).
병합 커밋(Merge pull request …)은 항목이 아니므로 검사하지 않는다.
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys

TYPES = ("feat", "fix", "perf", "refactor", "docs", "test", "chore", "build", "ci", "style", "revert")
CC = re.compile(r"^(?P<type>[a-zA-Z]+)(?:\((?P<scope>[^)]*)\))?(?P<bang>!)?:\s*(?P<desc>.+)$")
PR_IN_SUBJECT = re.compile(r"\(#(\d+)\)")
MERGE_PR = re.compile(r"^Merge pull request #(\d+)")
BREAKING = re.compile(r"^BREAKING[ -]CHANGE:", re.M)

# 바뀐 파일로 알아보는 것 (메시지에 안 적혀 있어도 사람이 할 일이 생기는 변경)
FILE_FLAGS = [
    ("마이그레이션", re.compile(r"(^|/)(db/migration|migrations?|flyway|liquibase)/|\.sql$", re.I)),
    ("설정", re.compile(r"(^|/)application[^/]*\.(ya?ml|properties)$|\.env\.example$|(^|/)config/|docker-compose[^/]*\.ya?ml$", re.I)),
    ("의존성", re.compile(r"(^|/)(build\.gradle(\.kts)?|pom\.xml|package\.json|requirements[^/]*\.txt|pyproject\.toml|go\.mod|libs\.versions\.toml)$", re.I)),
]

# 공개 노트에 옮기면 안 될 수 있는 것 (커밋 메시지에 있으면 알려만 준다)
INTERNAL = [
    ("주소", re.compile(r"https?://[^\s)>\]]+")),
    ("IP", re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}\b")),
    ("이메일", re.compile(r"\b[\w.+-]+@[\w-]+\.[\w.-]+\b")),
    ("티켓 번호", re.compile(r"\b[A-Z][A-Z0-9]+-\d+\b")),
]

# 이미 쓰는 릴리스 도구 (있으면 스킬이 CHANGELOG·Release 를 직접 만들지 않는다. references/tools.md)
TOOL_FILES = [
    ("release-please", ("release-please-config.json", ".release-please-manifest.json")),
    ("semantic-release", (".releaserc", ".releaserc.json", ".releaserc.yml", ".releaserc.yaml", ".releaserc.js",
                          "release.config.js", "release.config.cjs")),
    ("git-cliff", ("cliff.toml",)),
    ("changesets", (".changeset/config.json",)),
]
WORKFLOW_RELEASE = re.compile(r"gh\s+release\s+(create|edit)|action-gh-release|release-please-action|semantic-release|create-release")

TRAILER = re.compile(r"^(Co-Authored-By|Signed-off-by|Reviewed-by|Change-Id):", re.I)
HEX = re.compile(r"(?<![0-9A-Za-z])[0-9a-f]{7,40}(?![0-9A-Za-z])")
PR_REF = re.compile(r"(?<![\w&])#(\d+)\b")


def git(*args, check=True):
    r = subprocess.run(["git", "-c", "core.quotepath=false", *args], capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    if check and r.returncode != 0:
        sys.exit(f"git {' '.join(args)} 실패: {r.stderr.strip()}")
    return r.stdout if r.returncode == 0 else None


def base_ref(to):
    """범위 시작: 끝(to) 이전의 가장 가까운 태그. to 자체가 태그면 그 앞 태그"""
    exact = git("describe", "--tags", "--exact-match", to, check=False)
    start = f"{to}^" if exact else to
    tag = git("describe", "--tags", "--abbrev=0", start, check=False)
    return tag.strip() if tag else None


def commits(frm, to):
    rng = f"{frm}..{to}" if frm else to
    out = git("log", "--reverse", "--name-only", "--date=short",
              "--format=%x1e%H%x1f%h%x1f%ad%x1f%P%x1f%s%x1f%b%x1f", rng)
    result = []
    for rec in out.split("\x1e")[1:]:
        parts = rec.split("\x1f")
        full, short, date, parents, subject, body = parts[:6]
        files = [f for f in parts[6].strip().splitlines() if f.strip()] if len(parts) > 6 else []
        c = {"hash": short, "full": full, "date": date, "subject": subject.strip(), "body": "\n".join(l for l in body.strip().splitlines() if not TRAILER.match(l)).strip(),
             "files": files, "merge": len(parents.split()) > 1}
        m = MERGE_PR.match(c["subject"])
        pr = m.group(1) if m else None
        if not pr:
            p = PR_IN_SUBJECT.search(c["subject"])
            pr = p.group(1) if p else None
        c["pr"] = pr
        m = CC.match(c["subject"])
        if m and m.group("type").lower() in TYPES:
            c["type"] = m.group("type").lower()
            c["scope"] = m.group("scope") or ""
            c["breaking"] = bool(m.group("bang")) or bool(BREAKING.search(c["body"]))
        else:
            c["type"] = None   # 규칙 밖 커밋: AI가 바뀐 파일을 보고 분류한다
            c["scope"] = ""
            c["breaking"] = bool(BREAKING.search(c["body"]))
        c["flags"] = sorted({name for name, rx in FILE_FLAGS for f in files if rx.search(f)})
        text = c["subject"] + "\n" + c["body"]
        c["internal"] = sorted({f"{name}: {v}" for name, rx in INTERNAL for v in rx.findall(text)})
        result.append(c)
    return result


def recorded_in(changelog, cs):
    """CHANGELOG 에 이미 해시·PR 번호가 적힌 커밋 (같은 내용을 두 번 쓰지 않으려고)"""
    if not changelog or not os.path.exists(changelog):
        return set()
    text = open(changelog, encoding="utf-8", errors="replace").read()
    prs = set(PR_REF.findall(text))
    hexes = set(HEX.findall(text))
    done = set()
    for c in cs:
        if any(c["full"].startswith(h) for h in hexes) or (c["pr"] and c["pr"] in prs):
            done.add(c["hash"])
    return done


def tools_in_use():
    found = []
    for name, files in TOOL_FILES:
        if any(os.path.exists(f) for f in files):
            found.append(name)
    if os.path.exists("package.json"):
        try:
            pkg = json.load(open("package.json", encoding="utf-8"))
            deps = {**pkg.get("dependencies", {}), **pkg.get("devDependencies", {})}
            if "semantic-release" in deps or "release" in pkg:
                found.append("semantic-release")
        except (ValueError, OSError):
            pass
    wf_dir = os.path.join(".github", "workflows")
    if os.path.isdir(wf_dir):
        for f in sorted(os.listdir(wf_dir)):
            try:
                if WORKFLOW_RELEASE.search(open(os.path.join(wf_dir, f), encoding="utf-8", errors="replace").read()):
                    found.append(f"워크플로 .github/workflows/{f} (Release·CHANGELOG 를 자동으로 만듦)")
            except OSError:
                pass
    return sorted(set(found), key=found.index)


def next_version(tag, cs):
    """다음 버전 제안 (SemVer). 정하는 것은 사람이다"""
    m = re.match(r"^(v?)(\d+)\.(\d+)\.(\d+)$", tag or "")
    if not m:
        return None
    pre, ma, mi, pa = m.group(1), int(m.group(2)), int(m.group(3)), int(m.group(4))
    items = [c for c in cs if not c["merge"]]
    if any(c["breaking"] for c in items):
        ma, mi, pa = (ma + 1, 0, 0) if ma > 0 else (ma, mi + 1, 0)   # 0.x 는 minor 를 올린다
    elif any(c["type"] == "feat" for c in items):
        mi, pa = mi + 1, 0
    else:
        pa += 1
    return f"{pre}{ma}.{mi}.{pa}"


def add_pr_details(cs):
    """--gh: PR 제목·본문·라벨을 읽기만 한다. gh 가 없거나 로그인 안 했으면 조용히 건너뛴다"""
    if not shutil.which("gh"):
        return "gh 없음: PR 정보 없이 커밋만 씀"
    seen = {}
    for c in cs:
        n = c["pr"]
        if not n:
            continue
        if n not in seen:
            r = subprocess.run(["gh", "pr", "view", n, "--json", "number,title,body,labels"], capture_output=True,
                               text=True, encoding="utf-8", errors="replace")
            if r.returncode != 0:
                return "gh 로 PR 을 읽지 못함 (gh auth status 확인): PR 정보 없이 커밋만 씀"
            d = json.loads(r.stdout)
            seen[n] = {"title": d.get("title", ""), "labels": [l.get("name") for l in d.get("labels", [])],
                       "body": (d.get("body") or "")[:600]}
        c["pr_info"] = seen[n]
    return None


def summary(frm, to, cs, done, tools, nxt, note):
    items = [c for c in cs if not c["merge"]]
    lines = [f"범위: {frm or '(태그 없음: 첫 커밋부터)'}..{to} · 커밋 {len(items)}개"
             + (f" (병합 커밋 {len(cs) - len(items)}개 제외)" if len(cs) != len(items) else "")]
    if nxt:
        lines.append(f"다음 버전 제안: {nxt} (SemVer, 정하는 것은 사람)")
    if tools:
        lines.append("이미 쓰는 릴리스 도구: " + ", ".join(tools) + " → references/tools.md")
    if note:
        lines.append(note)
    if done:
        lines.append("CHANGELOG 에 이미 있음: " + ", ".join(sorted(done)))

    def row(c):
        tag = [c["type"] or "규칙 밖"]
        if c["scope"]:
            tag.append(c["scope"])
        s = f"- {c['hash']} {c['date']} [{'/'.join(tag)}] {c['subject']}"
        if c["breaking"]:
            s += "  ⚠️ BREAKING"
        if c["flags"]:
            s += "  ⚙️ " + "·".join(c["flags"])
        if c["hash"] in done:
            s += "  (CHANGELOG 에 있음)"
        out = [s]
        if c["body"]:
            out += ["    " + l for l in c["body"].splitlines()[:6] if l.strip()]
        if c["files"]:
            shown = c["files"][:8]
            out.append("    파일: " + ", ".join(shown) + (f" 외 {len(c['files']) - 8}개" if len(c["files"]) > 8 else ""))
        if c.get("pr_info"):
            p = c["pr_info"]
            out.append(f"    PR #{c['pr']}: {p['title']}" + (f" [{', '.join(p['labels'])}]" if p["labels"] else ""))
        if c["internal"]:
            out.append("    🔒 공개 노트에 옮기지 말 것 후보: " + "; ".join(c["internal"]))
        return out

    groups = {}
    for c in items:
        groups.setdefault(c["type"] or "규칙 밖", []).append(c)
    order = [t for t in ("feat", "fix", "perf", "refactor", "docs", "test", "build", "ci", "chore", "style", "revert") if t in groups]
    if "규칙 밖" in groups:
        order.append("규칙 밖")
    for t in order:
        lines.append(f"\n## {t} ({len(groups[t])})")
        for c in groups[t]:
            lines += row(c)
    flagged = [c for c in items if c["breaking"] or c["flags"]]
    if flagged:
        lines.append("\n## 사람이 할 일이 생길 수 있는 변경 (Breaking·마이그레이션·설정·의존성)")
        for c in flagged:
            what = (["BREAKING"] if c["breaking"] else []) + c["flags"]
            lines.append(f"- {c['hash']} {'·'.join(what)}: {c['subject']}")
    return "\n".join(lines)


def check(draft, cs):
    text = sys.stdin.read() if draft == "-" else open(draft, encoding="utf-8", errors="replace").read()
    items = [c for c in cs if not c["merge"]]
    hexes = set(HEX.findall(text))
    prs = set(PR_REF.findall(text))
    missing = [c for c in items if not (any(c["full"].startswith(h) for h in hexes) or (c["pr"] and c["pr"] in prs))]
    all_full = [c["full"] for c in cs]
    all_prs = {c["pr"] for c in cs if c["pr"]}
    unknown_hex = sorted(h for h in hexes if not any(f.startswith(h) for f in all_full))
    unknown_pr = sorted((p for p in prs if p not in all_prs), key=int)
    print(f"초안 검사: 커밋 {len(items)}개 중 {len(items) - len(missing)}개 들어감")
    for c in missing:
        print(f"  누락: {c['hash']} {c['subject']} → 항목에 넣거나 '제외' 목록에 해시와 이유를 적으세요")
    for h in unknown_hex:
        print(f"  범위에 없는 해시: {h} → 지어낸 항목인지 확인하세요")
    for p in unknown_pr:
        print(f"  범위에 없는 PR: #{p} → 지어낸 항목인지 확인하세요")
    ok = not (missing or unknown_hex or unknown_pr)
    print("통과" if ok else "불통과")
    return 0 if ok else 1


def main():
    ap = argparse.ArgumentParser(description="릴리스 노트 재료 모으기·초안 검사 (읽기만)")
    ap.add_argument("--from", dest="frm", help="범위 시작 (기본: 마지막 태그)")
    ap.add_argument("--to", default="HEAD", help="범위 끝 (기본 HEAD)")
    ap.add_argument("--changelog", default="CHANGELOG.md")
    ap.add_argument("--gh", action="store_true", help="gh 로 PR 정보도 읽기")
    ap.add_argument("--json", action="store_true")
    ap.add_argument("--check", metavar="DRAFT", help="초안 파일 검사")
    a = ap.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")   # Windows 콘솔(cp949)에서 이모지·한글이 깨지지 않게
    if git("rev-parse", "--is-inside-work-tree", check=False) is None:
        sys.exit("git 저장소가 아닙니다")
    frm = a.frm or base_ref(a.to)
    cs = commits(frm, a.to)
    if a.check:
        sys.exit(check(a.check, cs))
    note = add_pr_details(cs) if a.gh else None
    done = recorded_in(a.changelog, cs)
    tools = tools_in_use()
    nxt = next_version(frm, cs)
    if a.json:
        print(json.dumps({"from": frm, "to": a.to, "next_version": nxt, "tools": tools, "note": note,
                          "recorded": sorted(done), "commits": cs}, ensure_ascii=False, indent=1))
    else:
        print(summary(frm, a.to, cs, done, tools, nxt, note))


if __name__ == "__main__":
    main()
