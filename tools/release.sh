#!/usr/bin/env bash
# 배포 준비: kit을 빌드해 dist/kit.jar 에 넣는다. 팀원은 이 jar를 git으로 받아서 빌드 없이(Java만으로) 쓴다.
#   tools/release.sh 0.7.0
# 하는 일: CHANGELOG에 v0.7.0 절이 있는지 확인 → 원격 main 최신·직전 태그 포함·커밋 안 한 수정·태그 중복 확인 → cli/build.gradle 버전 변경 → 테스트·빌드 → dist/kit.jar 교체 → 검사 → 업그레이드 시험 → 화면 점검
# 커밋·태그·푸시는 하지 않는다. 마지막에 다음 명령을 보여 준다.
set -euo pipefail
cd "$(dirname "$0")/.."

ver="${1:-}"
ver="${ver#v}"
[[ "$ver" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "사용: tools/release.sh 0.7.0" >&2; exit 1; }
grep -q "^## v$ver" CHANGELOG.md || { echo "CHANGELOG.md 맨 위에 '## v$ver' 절을 먼저 쓰세요" >&2; exit 1; }
if git rev-parse -q --verify "refs/tags/v$ver" >/dev/null; then echo "태그 v$ver 이 이미 있습니다" >&2; exit 1; fi

# 여러 세션이 함께 일하므로: jar는 이 작업 폴더로 만든다. 원격에 올라간 남의 커밋이 빠지면 팀원에게는 롤백이 되고,
# 남의 미커밋 수정이 섞이면 덜 된 기능이 나간다. 같은 버전을 두 곳에서 고르는 것도 여기서 막는다
if [ "${KIT_RELEASE_SKIP_REMOTE:-}" != "1" ]; then
  git fetch -q origin main || { echo "원격(origin)을 받아 오지 못했습니다. 네트워크를 확인하세요 (원격 확인을 건너뛰려면 KIT_RELEASE_SKIP_REMOTE=1)" >&2; exit 1; }
  if ! git merge-base --is-ancestor origin/main HEAD; then
    echo "원격 main에 이 폴더에 없는 커밋이 $(git rev-list --count HEAD..origin/main)개 있습니다. 이대로 만들면 그 변경이 빠진 jar가 나갑니다:" >&2
    git log --oneline HEAD..origin/main | head -10 | sed 's/^/  /' >&2
    echo "먼저 받으세요: git pull --rebase origin main" >&2
    exit 1
  fi
  if [ -n "$(git ls-remote --tags origin "refs/tags/v$ver")" ]; then
    echo "원격에 태그 v$ver 이 이미 있습니다. 다른 세션이 먼저 배포했는지 확인하고 다음 버전을 쓰세요" >&2; exit 1
  fi
  git fetch -q --tags origin || true
fi
# 직전 태그를 품지 않으면 그 태그로 나간 기능이 팀원에게서 사라진다 (kit sync 도 이런 태그는 건너뛴다)
prev=$(git tag -l 'v*' --sort=-v:refname | head -1)
if [ -n "$prev" ] && ! git merge-base --is-ancestor "$prev" HEAD; then
  echo "직전 태그 $prev 이 이 커밋에 들어 있지 않습니다. 그대로 배포하면 $prev 의 변경이 빠집니다. $prev 를 받은 main 위에서 다시 실행하세요" >&2
  exit 1
fi
# 배포가 바꾸는 파일(CHANGELOG, 버전, dist)만 빼고 커밋 안 한 수정이 있으면 멈춘다. 새 파일은 jar에 들어가는 cli/ 아래만 본다
dirty=$(git status --porcelain --untracked-files=all -- . ':(exclude)CHANGELOG.md' ':(exclude)cli/build.gradle' ':(exclude)dist' \
  | awk '$1 != "??" || $2 ~ /^cli\//')
if [ -n "$dirty" ]; then
  echo "커밋하지 않은 수정이 있습니다. 다른 세션의 작업일 수 있으니 커밋하거나 치운 뒤 다시 실행하세요:" >&2
  echo "$dirty" | sed 's/^/  /' >&2
  exit 1
fi

# python3 이 없거나 Windows의 Microsoft Store 바로가기(실행하면 "Python"만 찍고 끝남)면 python, py -3 순서로 찾는다
py=()
for c in "python3" "python" "py -3"; do
  if $c -c 'import sys; sys.exit(sys.version_info[0] != 3)' >/dev/null 2>&1; then read -ra py <<< "$c"; break; fi
done
[ ${#py[@]} -gt 0 ] || { echo "Python 3 을 찾지 못했습니다 (python3, python, py -3)" >&2; exit 1; }
export PYTHONIOENCODING=utf-8   # Windows 콘솔 기본 인코딩(cp949)에서 검사 스크립트의 한글·기호 출력이 멈추지 않게

# jar는 작업 폴더의 파일로 만든다. .gitattributes가 리소스를 LF로 정해도 편집기·스크립트가 CRLF로 저장하면
# git은 줄바꿈만 다른 파일을 바뀌지 않은 것으로 봐서 다시 쓰지 않고, 그대로 jar에 들어가 release-check가 실패한다 (v0.57.1)
crlf=$(git ls-files --eol -- cli/src/main/resources | awk -F'\t' '{split($1, e, " "); if (e[2] == "w/crlf") print $2}')
if [ -n "$crlf" ]; then
  echo "리소스 파일에 CRLF 줄바꿈이 있어 배포 jar가 소스와 달라집니다:" >&2
  echo "$crlf" | sed 's/^/  /' >&2
  echo "커밋한 파일이면 LF로 다시 받으세요: rm <파일> && git checkout -- <파일>" >&2
  exit 1
fi

echo "1/6 버전 $ver 로 변경 (cli/build.gradle)"
sed -i.bak -E "s/^version = '.*'/version = '$ver'/" cli/build.gradle && rm -f cli/build.gradle.bak

echo "2/6 테스트·빌드"
rm -f cli/build/libs/kit-*-all.jar
(cd cli && sh gradlew --quiet test fatJar)

echo "3/6 dist/kit.jar 교체"
mkdir -p dist
cp "cli/build/libs/kit-$ver-all.jar" dist/kit.jar
(cd dist && { command -v sha256sum >/dev/null && sha256sum kit.jar || shasum -a 256 kit.jar; } > kit.jar.sha256)   # 팀원 PC가 받은 jar를 이 지문과 비교한다
"${py[@]}" tools/check_dist.py

echo "4/6 스킬·eval·보안 검사"
"${py[@]}" tools/check_security.py | tail -1
"${py[@]}" tools/validate_skills.py | tail -1
"${py[@]}" tools/eval/test_grader.py | tail -1
"${py[@]}" tools/check_docs.py >/dev/null || { "${py[@]}" tools/check_docs.py; exit 1; }   # README 숫자가 실제와 같은지

echo "5/6 업그레이드 시험 (직전 태그 → 지금 커밋한 소스, 쓰던 흔적 유지·되돌리기)"
# 태그를 올리면 6시간 안에 모르는 사용자까지 받으므로, 올리기 전에 막는다. 소스 변경은 커밋해 둔 것만 시험한다
bash tools/ci/upgrade.sh | tail -1

echo "6/6 화면 점검 (고정 시안 데이터로 주요 칸이 빠지지 않았는지, tools/ci/ui_check.mjs)"
# 조건에 따라 칸이 통째로 숨는 일(DB 없음·Docker 꺼짐·다른 PC 태스크 등)을 배포 전에 잡는다. Chrome·Node가 없으면 건너뛴다
if command -v node >/dev/null; then
  set +e; node tools/ci/ui_check.mjs dist/kit.jar; rc=$?; set -e
  [ $rc -eq 1 ] && { echo "화면 점검이 실패해 배포를 멈춥니다" >&2; exit 1; }
else
  echo "화면 점검 건너뜀: node 없음"
fi

echo
echo "준비 끝. 확인 후:"
echo "  git add CHANGELOG.md cli/build.gradle dist/kit.jar dist/kit.jar.sha256 <바꾼 파일들>"
echo "  git commit  (한글 Conventional Commits)"
echo "  git tag v$ver && git push --atomic origin main v$ver"   # main이 거절되면(다른 세션이 먼저 푸시) 태그도 올라가지 않는다
