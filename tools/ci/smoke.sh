#!/usr/bin/env bash
# 운영체제별 실사용 시험 (CI 전용). 이미 설치된 kit 으로 업데이트 → 점검 → AI 도구 감지 → 화면 → 완전 삭제까지 확인한다.
# 깨끗한 일회용 서버에서만 돌린다: 진짜 홈 폴더(~/.kit, ~/.claude)를 지운다.
set -euo pipefail

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) win=1; home="$USERPROFILE"; kit="$home/.kit/bin/kit.cmd" ;;
  *) win=0; home="$HOME"; kit="$home/.kit/bin/kit" ;;
esac
fail() { printf '[실패] %s\n' "$*" >&2; echo "::error title=운영체제별 시험::$*"; exit 1; }
step() { printf '\n== %s\n' "$*"; }

step "설치 결과"
[ -f "$home/.kit/bin/kit.jar" ] || fail "kit.jar 가 없습니다"
[ -f "$kit" ] || fail "kit 실행 파일이 없습니다: $kit"
"$kit" --version
"$kit" list | tee /tmp/kit-list.txt
grep -q "claude: 스킬" /tmp/kit-list.txt || fail "Claude Code 에 설치되지 않았습니다"
ls "$home/.claude/skills" | head -3
[ -n "$(ls "$home/.claude/skills")" ] || fail "스킬이 깔리지 않았습니다"

step "업데이트 (kit sync)"
"$kit" sync | tee /tmp/kit-sync.txt
grep -q "\[오류\]" /tmp/kit-sync.txt && fail "sync 오류"

step "가짜 AI 도구 감지"
if [ "$win" = 1 ]; then
  mkdir -p "$APPDATA/npm"
  printf '@echo off\r\necho fake claude\r\n' > "$APPDATA/npm/claude.cmd"   # npm 으로 깐 도구 자리
else
  mkdir -p "$home/.local/bin"
  printf '#!/bin/sh\necho fake claude\n' > "$home/.local/bin/claude"
  chmod +x "$home/.local/bin/claude"
fi
"$kit" doctor | tee /tmp/kit-doctor.txt || true
grep -q "화면에서 실행할 AI 도구: Claude Code" /tmp/kit-doctor.txt || fail "doctor 가 가짜 claude 를 찾지 못했습니다"

step "화면 잠시 중지 (kit ui 는 안내만 하고 끝남)"
if "$kit" ui --background --no-open > /tmp/kit-ui-paused.txt 2>&1; then fail "kit ui 가 쉬는 중인데 성공으로 끝났습니다"; fi
grep -q "잠시 쉬고" /tmp/kit-ui-paused.txt || fail "kit ui 가 쉬는 중이라는 안내를 보여 주지 않았습니다"

step "화면 서버 (KIT_UI_ENABLE=1 kit ui --background: 다시 켤 때를 위한 시험)"
KIT_UI_ENABLE=1 "$kit" ui --background --no-open | tee /tmp/kit-ui.txt
url="$(grep -o 'http://127.0.0.1:[0-9]*/?t=[0-9a-f]*' /tmp/kit-ui.txt | head -1)"
[ -n "$url" ] || fail "kit ui --background 가 주소를 알려 주지 않았습니다"
port="$(printf '%s' "$url" | sed -E 's|.*:([0-9]+)/.*|\1|')"
token="${url##*t=}"
curl -fsS -H "X-Kit-Token: $token" "http://127.0.0.1:$port/api/state" -o /tmp/kit-state.json || fail "/api/state 가 응답하지 않습니다"
grep -q '"agentsCli"' /tmp/kit-state.json || fail "/api/state 에 agentsCli 가 없습니다"
grep -q '"id":"claude"' /tmp/kit-state.json || fail "화면이 가짜 claude 를 찾지 못했습니다"
code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$port/api/state")"
[ "$code" = 403 ] || fail "열쇠 없이도 응답합니다 (HTTP $code)"
# 화면 서버는 켜 둔 채로 완전 삭제한다 (완전 삭제가 뒤에서 켜진 화면을 먼저 꺼야 Windows에서 kit.jar 까지 지워진다)

step "완전 삭제 (kit uninstall --purge)"
"$kit" uninstall --purge || true
for _ in $(seq 1 20); do [ -e "$home/.kit" ] || break; sleep 1; done   # Windows: 실행 중이던 kit.jar 는 kit 이 끝난 뒤 지워진다
[ ! -e "$home/.kit" ] || { ls -R "$home/.kit" | head -20; fail "~/.kit 이 남았습니다"; }
curl -s -o /dev/null "http://127.0.0.1:$port/" && fail "완전 삭제 뒤에도 화면 서버가 켜져 있습니다"
[ ! -e "$home/.claude/skills" ] || fail "~/.claude/skills 가 남았습니다"
if [ -f "$home/.claude/CLAUDE.md" ]; then
  grep -q "team-ai-kit" "$home/.claude/CLAUDE.md" && fail "CLAUDE.md 에 키트 구역이 남았습니다"
fi
if [ "$win" = 1 ]; then
  powershell -NoProfile -Command "[Environment]::GetEnvironmentVariable('Path','User')" | grep -qi '\.kit\\bin' && fail "Windows 사용자 PATH 에 .kit\\bin 이 남았습니다"
fi
for rc in .zshrc .bashrc .profile; do
  [ -f "$home/$rc" ] && grep -q "# team-ai-kit" "$home/$rc" && fail "$rc 에 PATH 줄이 남았습니다"
done
printf '\n시험 통과\n'
