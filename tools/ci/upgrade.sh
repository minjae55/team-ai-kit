#!/usr/bin/env bash
# 업그레이드 시험: 직전 배포 버전을 쓰던 사람이 이 커밋의 버전으로 업데이트해도 깨지지 않는지 확인한다.
# 직전 태그로 설치 → 쓰던 흔적(꺼 둔 스킬, 평가, 오류 기록) 남기기 → 새 버전으로 sync → 점검·흔적 확인 → 되돌리기.
# 임시 홈(KIT_HOME_DIR)에서만 돌아서 이 PC의 ~/.kit 은 건드리지 않는다. 로컬에서도 돌릴 수 있다.
#   bash tools/ci/upgrade.sh [시작할 태그]   (생략하면 이 커밋 직전의 배포 태그)
set -euo pipefail

ws="$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)"
fail() { printf '[실패] %s\n' "$*" >&2; [ -n "${GITHUB_ACTIONS:-}" ] && echo "::error title=업그레이드 시험::$*"; exit 1; }
step() { printf '\n== %s\n' "$*"; }

head_sha="$(git -C "$ws" rev-parse HEAD)"
cur_tag="$(git -C "$ws" describe --tags --exact-match HEAD 2>/dev/null || true)"
from="${1:-$(git -C "$ws" tag -l 'v*' --sort=-v:refname | grep -vx "${cur_tag:-none}" | head -1)}"
[ -n "$from" ] || { echo "이전 배포 태그가 없어 건너뜁니다"; exit 0; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
home="$tmp/home"
mkdir -p "$home/.claude"   # Claude Code 가 있는 PC 흉내
export KIT_HOME_DIR="$home" KIT_NO_UI=1
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=advice.detachedHead GIT_CONFIG_VALUE_0=false
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    # Windows의 Java는 화면 출력을 시스템 코드페이지(cp949 등)로 내보내, 아래의 한글 grep 확인이 빗나간다. 출력 인코딩만 UTF-8로
    export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8" ;;
esac
kit="$home/.kit/bin/kit"
sha() { (command -v sha256sum >/dev/null && sha256sum "$1" || shasum -a 256 "$1") | awk '{print $1}'; }

step "새 버전 준비: 이 커밋을 소스에서 빌드해 v99.0.0 으로 태그 (실제 배포처럼 dist/kit.jar 에 넣음)"
up="$tmp/upstream"
git clone --quiet "$ws" "$up"
git -C "$up" checkout --quiet "$head_sha"
(cd "$up/cli" && sh gradlew --quiet fatJar)
cp "$(ls "$up"/cli/build/libs/kit-*-all.jar | sort -V | tail -1)" "$up/dist/kit.jar"
printf '%s  kit.jar\n' "$(sha "$up/dist/kit.jar")" > "$up/dist/kit.jar.sha256"
git -C "$up" -c user.name=ci -c user.email=ci@example.invalid commit --quiet --allow-empty -am "새 버전 (업그레이드 시험)"
git -C "$up" tag v99.0.0
new_sha="$(sha "$up/dist/kit.jar")"

step "$from 설치 (그 버전의 install.sh 와 빌드된 jar 그대로)"
git clone --quiet "$up" "$home/.kit/repo"
git -C "$home/.kit/repo" checkout --quiet "$from"
bash "$home/.kit/repo/install.sh" --version "$from" > "$tmp/install.log" 2>&1 || { cat "$tmp/install.log"; fail "$from 설치 실패"; }
old_ver="$("$kit" --version)"
echo "설치됨: $old_ver"

step "쓰던 흔적 남기기"
off="$(ls "$home/.claude/skills" | head -1)"
[ -n "$off" ] || fail "$from 설치 후 스킬이 없습니다"
"$kit" skill disable "$off" > /dev/null
# 오래된 버전에는 없는 명령도 있어서, 있는 것만 남기고 남긴 것만 확인한다
"$kit" rate code-review up --note "업그레이드 시험" > /dev/null 2>&1 && echo "평가 1건" || echo "평가: $from 에 없는 명령, 건너뜀"
archived=0
"$kit" archive add --request "업그레이드 시험 요청" --wrong "틀린 답" --truth "맞는 답" --evidence "" --skill code-review > /dev/null 2>&1 && archived=1
[ "$archived" = 1 ] && echo "오류 기록 1건" || echo "오류 기록: $from 에 없는 명령, 건너뜀"
echo "꺼 둔 스킬: $off"

step "새 버전으로 업데이트 (kit sync)"
"$kit" sync 2>&1 | tee "$tmp/sync.log"
grep -q "\[오류\]" "$tmp/sync.log" && fail "sync 중 오류"
[ -f "$home/.kit/bin/kit.jar.new" ] && mv "$home/.kit/bin/kit.jar.new" "$home/.kit/bin/kit.jar"   # Windows 식 교체 대기분
[ "$(sha "$home/.kit/bin/kit.jar")" = "$new_sha" ] || fail "kit 명령이 새 버전으로 바뀌지 않았습니다"
[ "$(git -C "$home/.kit/repo" describe --tags --exact-match HEAD)" = v99.0.0 ] || fail "키트 저장소가 새 버전으로 바뀌지 않았습니다"

step "업데이트 뒤 점검"
"$kit" doctor > "$tmp/doctor.log" 2>&1 || { cat "$tmp/doctor.log"; fail "업데이트 뒤 kit doctor 에 오류가 있습니다"; }
[ ! -e "$home/.claude/skills/$off" ] || fail "꺼 둔 스킬($off)이 업데이트 뒤 다시 켜졌습니다"
[ "$archived" = 0 ] || "$kit" archive list | grep -q "업그레이드 시험 요청" || fail "업데이트 뒤 오류 기록이 사라졌습니다"
[ "$(grep -c 'team-ai-kit:start' "$home/.claude/CLAUDE.md")" = 1 ] || fail "CLAUDE.md 의 키트 구역이 1개가 아닙니다"
"$kit" list > /dev/null || fail "kit list 실패"
"$kit" recap > /dev/null || fail "kit recap 실패"
echo "점검 오류 0, 꺼 둔 스킬·오류 기록 유지, 키트 구역 1개"

step "되돌리기 (kit rollback)"
"$kit" rollback > "$tmp/rollback.log" 2>&1 || { cat "$tmp/rollback.log"; fail "kit rollback 실패"; }
[ -f "$home/.kit/bin/kit.jar.new" ] && mv "$home/.kit/bin/kit.jar.new" "$home/.kit/bin/kit.jar"
[ "$("$kit" --version)" = "$old_ver" ] || fail "되돌린 뒤 버전이 $old_ver 이 아닙니다: $("$kit" --version)"
"$kit" doctor > /dev/null 2>&1 || fail "되돌린 뒤 kit doctor 에 오류가 있습니다"

printf '\n업그레이드 시험 통과: %s → 이 커밋 → 되돌리기\n' "$from"
