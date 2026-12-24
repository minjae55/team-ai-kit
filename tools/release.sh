#!/usr/bin/env bash
# 배포 준비: kit을 빌드해 dist/kit.jar 에 넣는다. 팀원은 이 jar를 git으로 받아서 빌드 없이(Java만으로) 쓴다.
#   tools/release.sh 0.7.0
# 하는 일: CHANGELOG에 v0.7.0 절이 있는지 확인 → cli/build.gradle 버전 변경 → 테스트·빌드 → dist/kit.jar 교체 → 검사 → 업그레이드 시험
# 커밋·태그·푸시는 하지 않는다. 마지막에 다음 명령을 보여 준다.
set -euo pipefail
cd "$(dirname "$0")/.."

ver="${1:-}"
ver="${ver#v}"
[[ "$ver" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "사용: tools/release.sh 0.7.0" >&2; exit 1; }
grep -q "^## v$ver" CHANGELOG.md || { echo "CHANGELOG.md 맨 위에 '## v$ver' 절을 먼저 쓰세요" >&2; exit 1; }
if git rev-parse -q --verify "refs/tags/v$ver" >/dev/null; then echo "태그 v$ver 이 이미 있습니다" >&2; exit 1; fi

# python3 이 없거나 Windows의 Microsoft Store 바로가기(실행하면 "Python"만 찍고 끝남)면 python, py -3 순서로 찾는다
py=()
for c in "python3" "python" "py -3"; do
  if $c -c 'import sys; sys.exit(sys.version_info[0] != 3)' >/dev/null 2>&1; then read -ra py <<< "$c"; break; fi
done
[ ${#py[@]} -gt 0 ] || { echo "Python 3 을 찾지 못했습니다 (python3, python, py -3)" >&2; exit 1; }
export PYTHONIOENCODING=utf-8   # Windows 콘솔 기본 인코딩(cp949)에서 검사 스크립트의 한글·기호 출력이 멈추지 않게

echo "1/5 버전 $ver 로 변경 (cli/build.gradle)"
sed -i.bak -E "s/^version = '.*'/version = '$ver'/" cli/build.gradle && rm -f cli/build.gradle.bak

echo "2/5 테스트·빌드"
rm -f cli/build/libs/kit-*-all.jar
(cd cli && sh gradlew --quiet test fatJar)

echo "3/5 dist/kit.jar 교체"
mkdir -p dist
cp "cli/build/libs/kit-$ver-all.jar" dist/kit.jar
(cd dist && { command -v sha256sum >/dev/null && sha256sum kit.jar || shasum -a 256 kit.jar; } > kit.jar.sha256)   # 팀원 PC가 받은 jar를 이 지문과 비교한다
"${py[@]}" tools/check_dist.py

echo "4/5 스킬·eval·보안 검사"
"${py[@]}" tools/check_security.py | tail -1
"${py[@]}" tools/validate_skills.py | tail -1
"${py[@]}" tools/eval/test_grader.py | tail -1
"${py[@]}" tools/check_docs.py >/dev/null || { "${py[@]}" tools/check_docs.py; exit 1; }   # README 숫자가 실제와 같은지

echo "5/5 업그레이드 시험 (직전 태그 → 지금 커밋한 소스, 쓰던 흔적 유지·되돌리기)"
# 태그를 올리면 6시간 안에 모르는 사용자까지 받으므로, 올리기 전에 막는다. 소스 변경은 커밋해 둔 것만 시험한다
bash tools/ci/upgrade.sh | tail -1

echo
echo "준비 끝. 확인 후:"
echo "  git add CHANGELOG.md cli/build.gradle dist/kit.jar dist/kit.jar.sha256 <바꾼 파일들>"
echo "  git commit  (한글 Conventional Commits)"
echo "  git tag v$ver && git push origin main v$ver"
