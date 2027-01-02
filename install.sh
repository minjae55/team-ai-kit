#!/usr/bin/env bash
# team-ai-kit 처음 설치:
#   git clone https://github.com/minjae55/team-ai-kit.git ~/.kit/repo && ~/.kit/repo/install.sh
# 하는 일: kit 실행 파일 준비 → PATH 등록(물어봄) → kit install → 자동 업데이트·사용 기록 켜기(물어봄) → 점검
# 설치 끝에 키트 화면(kit ui)을 뒤에서 띄운다. 열지 않으려면 KIT_OPEN_UI=0 (CI·화면 없는 서버는 알아서 건너뜀). 그다음부터는 '팀 AI 키트' 앱이나 kit ui
# AI가 대신 설치하면 KIT_NONINTERACTIVE=1: 질문 없이 PATH·자동 업데이트를 건너뛴다 (AI는 채팅에서 동의를 받고 따로 켠다)
set -euo pipefail

home="${KIT_HOME_DIR:-$HOME}"
# Windows: HOME이 Cygwin·MSYS 폴더로 잡힌 PC가 있다. kit(Java)은 Windows 사용자 폴더를 쓰므로 그쪽에 맞춘다
case "$(uname -s 2>/dev/null)" in
  MINGW*|MSYS*|CYGWIN*)
    if [ -z "${KIT_HOME_DIR:-}" ] && [ -n "${USERPROFILE:-}" ] && command -v cygpath >/dev/null 2>&1; then
      home="$(cygpath -u "$USERPROFILE")"
    fi ;;
esac
# Windows(Git Bash)에서는 Java에 넘기는 홈 경로를 C:/Users/... 형식으로 바꾼다 (/c/Users/... 는 Java가 못 알아봄)
kit_home="$home"
case "$(uname -s 2>/dev/null)" in
  MINGW*|MSYS*|CYGWIN*) command -v cygpath >/dev/null 2>&1 && kit_home="$(cygpath -m "$home")" ;;
esac
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
bin="$home/.kit/bin"

say() { printf '%s\n' "$*"; }
die() { printf '[오류] %s\n' "$*" >&2; exit 1; }
# AI 도구의 셸은 터미널처럼 보여서 /dev/tty 검사만으로는 사람이 없다는 걸 모른다. 그러면 [Y/n]에서 멈춘다
interactive=0
if [ "${KIT_NONINTERACTIVE:-}" != "1" ] && [ -r /dev/tty ] && [ -t 1 ]; then interactive=1; fi

command -v git >/dev/null 2>&1 || die "git이 없습니다. git을 설치한 뒤 다시 실행하세요"
command -v java >/dev/null 2>&1 || die "Java가 없습니다. Java 8 이상을 설치한 뒤 다시 실행하세요"

say "1/5 kit 실행 파일 준비"
if [ -f "$repo/dist/kit.jar" ] && [ "${KIT_BUILD_FROM_SOURCE:-}" != "1" ]; then
  jar="$repo/dist/kit.jar"
  say "  빌드된 kit을 씁니다 (빌드 도구 불필요)"
  if [ -f "$repo/dist/kit.jar.sha256" ]; then   # 받은 jar가 배포 때 기록한 지문과 같은지 (깨진 파일·바꿔치기 방지)
    want="$(awk '{print $1}' "$repo/dist/kit.jar.sha256")"
    got="$( (command -v sha256sum >/dev/null && sha256sum "$jar" || shasum -a 256 "$jar") | awk '{print $1}')"
    [ "$want" = "$got" ] || die "dist/kit.jar 지문이 배포 기록과 다릅니다. 설치를 멈춥니다 (키트 관리자에게 알려 주세요)"
    say "  지문 확인: 배포 기록과 같음"
  fi
else
  say "  소스에서 빌드합니다 (처음엔 1~2분, 이후엔 몇 초). JDK 17이 없으면 Gradle이 자동으로 받습니다"
  rm -f "$repo"/cli/build/libs/kit-*-all.jar
  (cd "$repo/cli" && sh gradlew --quiet fatJar) || die "빌드 실패. 위 메시지를 확인하세요"
  jar="$(ls "$repo"/cli/build/libs/kit-*-all.jar | sort -V | tail -1)"
fi
mkdir -p "$bin"
cp "$jar" "$bin/kit.jar"
cp "$repo/cli/kit" "$bin/kit"
chmod +x "$bin/kit"
case "$(uname -s 2>/dev/null)" in
  MINGW*|MSYS*|CYGWIN*)   # Windows: PowerShell·CMD 에서도 kit 을 쓰도록 (Java 만으로 실행, bash 불필요)
    printf '@echo off\r\nif exist "%%~dp0kit.jar.new" move /y "%%~dp0kit.jar.new" "%%~dp0kit.jar" >nul\r\njava -jar "%%~dp0kit.jar" %%*\r\n' > "$bin/kit.cmd" ;;
esac
say "  $bin/kit"

say "2/5 PATH 등록"
case ":$PATH:" in
  *":$bin:"*) say "  이미 등록되어 있습니다" ;;
  *)
    case "${SHELL:-}" in
      */zsh) rc="$home/.zshrc" ;;
      */bash) rc="$home/.bashrc" ;;
      *) rc="$home/.profile" ;;
    esac
    line='export PATH="$HOME/.kit/bin:$PATH"  # team-ai-kit'
    answer="n"
    if [ "$interactive" = 1 ]; then
      printf '  %s 에 다음 한 줄을 추가할까요? [y/N]\n    %s\n  > ' "$rc" "$line"
      read -r answer < /dev/tty || answer="n"
    fi
    if [ "$answer" = "y" ] || [ "$answer" = "Y" ]; then
      grep -qF '.kit/bin' "$rc" 2>/dev/null || printf '\n%s\n' "$line" >> "$rc"
      say "  추가했습니다. 새 터미널부터 kit 명령을 쓸 수 있습니다"
    else
      say "  건너뜀. 직접 추가하려면: echo '$line' >> $rc"
    fi
    ;;
esac
export PATH="$bin:$PATH"

say "3/5 kit install"
# 받아 온 저장소(회사·팀 키트)를 그대로 쓰도록 주소를 넘긴다 (키트 레포가 아직 없을 때 같은 곳에서 받음)
if [ -z "${KIT_REPO:-}" ]; then
  origin="$(git -C "$repo" remote get-url origin 2>/dev/null || true)"
  [ -n "$origin" ] && export KIT_REPO="$origin"
fi
KIT_HOME_DIR="$kit_home" "$bin/kit" install "$@"

say "4/5 자동 업데이트·사용 기록"
if KIT_HOME_DIR="$kit_home" "$bin/kit" auto status 2>/dev/null | grep -q "켜짐"; then
  say "  이미 켜져 있습니다"
else
  answer="n"
  if [ "$interactive" = 1 ]; then
    printf '  6시간마다 자동으로 최신 버전을 받고(운영체제 예약 작업, 모든 AI 도구), 팀 기능(푸시 자동 리뷰·작업 충돌 알림·아침 메모)과 스킬 사용 기록을 켤까요? (Claude Code는 ~/.claude/settings.json 에 키트 훅 추가, 백업함) [Y/n]\n  > '
    read -r answer < /dev/tty || answer="n"
    [ -z "$answer" ] && answer="y"
  fi
  if [ "$answer" = "y" ] || [ "$answer" = "Y" ]; then
    KIT_HOME_DIR="$kit_home" "$bin/kit" auto on | sed 's/^/  /'
  else
    say "  건너뜀. 자동 업데이트와 팀 기능(푸시 자동 리뷰·충돌 알림·아침 메모)이 꺼져 있어요. 켜려면: kit auto on"
  fi
fi

say "5/5 점검"
KIT_HOME_DIR="$kit_home" "$bin/kit" doctor | sed 's/^/  /' || true

say ""
say "설치 끝. 새 Claude 세션부터 팀 스킬이 적용됩니다."
# 화면을 띄울 수 없는 곳(CI, 디스플레이 없는 Linux 서버)과 끄라고 한 경우는 건너뛴다. KIT_NO_UI=1 은 예전 이름
open_ui=1
if [ "${KIT_OPEN_UI:-}" = "0" ] || [ "${KIT_NO_UI:-}" = "1" ] || [ -n "${CI:-}" ]; then open_ui=0; fi
if [ "$(uname -s 2>/dev/null)" = "Linux" ] && [ -z "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]; then open_ui=0; fi
[ "${KIT_OPEN_UI:-}" = "1" ] && open_ui=1
if [ "$open_ui" = 1 ]; then
  # 뒤에서 띄우므로 이 창(또는 AI 도구)이 끝나도 화면은 켜져 있다
  say "kit 화면을 엽니다"
  KIT_HOME_DIR="$kit_home" "$bin/kit" ui --background | sed 's/^/  /' || say "  화면을 열지 못했습니다. 나중에 kit ui 로 여세요"
fi
case "$(uname -s 2>/dev/null)" in
  Darwin) say "다음부터는 Spotlight(⌘+Space)나 Launchpad에서 '팀 AI 키트'를 눌러 화면을 여세요" ;;
  MINGW*|MSYS*|CYGWIN*) say "다음부터는 시작 메뉴에서 '팀 AI 키트'를 눌러 화면을 여세요" ;;
  *) say "다음부터는 kit ui 로 화면을 여세요" ;;
esac
