#!/usr/bin/env bash
# team-ai-kit 한 줄 설치:
#   curl -fsSL https://raw.githubusercontent.com/minjae55/team-ai-kit/main/get.sh | bash
# 키트 레포를 ~/.kit/repo 에 받고(이미 있으면 최신으로) install.sh 를 실행한다.
# 회사·팀 키트 저장소에서 받으려면: curl -fsSL .../get.sh | KIT_REPO=<저장소 주소> bash
#   (비공개 저장소는 git 인증(SSH 키, Git Credential Manager 등)이 되어 있어야 한다. 토큰을 명령에 넣지 않는다)
set -euo pipefail
dir="${KIT_HOME_DIR:-$HOME}/.kit/repo"

# 처음 설치이고 저장소를 정하지 않았으면 팀으로 쓸지 개인으로 쓸지 묻는다 (사람이 터미널에서 실행할 때만)
if [ -z "${KIT_REPO:-}" ] && [ ! -d "$dir/.git" ] && [ "${KIT_NONINTERACTIVE:-}" != "1" ] && [ -r /dev/tty ] && [ -t 1 ]; then
  printf '팀으로 쓸래요, 개인으로 쓸래요?\n'
  printf '  팀: 팀 관리자에게 받은 팀 키트 저장소 주소를 붙여 넣고 Enter\n'
  printf '  개인: 그냥 Enter (기본 키트로 설치, 나중에 팀으로 바꿀 수 있어요)\n  > '
  read -r team_repo < /dev/tty || team_repo=""
  team_repo="$(printf '%s' "$team_repo" | tr -d '[:space:]')"
  if [ -n "$team_repo" ]; then
    export KIT_REPO="$team_repo"
    echo "팀 키트로 설치합니다: $team_repo"
  else
    echo "개인으로 설치합니다"
  fi
fi
repo_url="${KIT_REPO:-https://github.com/minjae55/team-ai-kit.git}"

# 저장소 주소에서 "소유자/이름"만 뽑아 비교 (https·ssh, .git 유무 차이는 같은 저장소로 본다)
slug() { printf '%s' "$1" | sed -E 's#^.*[:/]([^/:]+)/([^/]+)$#\1/\2#; s#\.git$##; s#/$##'; }

command -v git >/dev/null 2>&1 || { echo "[오류] git이 필요합니다. macOS는 터미널에서 'xcode-select --install', 그 외는 git을 설치한 뒤 다시 실행하세요" >&2; exit 1; }
if ! command -v java >/dev/null 2>&1 || ! java -version >/dev/null 2>&1; then
  echo "[오류] Java 8 이상이 필요합니다. https://adoptium.net 에서 설치한 뒤 다시 실행하세요" >&2; exit 1
fi

if [ -d "$dir/.git" ]; then
  current="$(git -C "$dir" remote get-url origin 2>/dev/null || true)"
  if [ -n "${KIT_REPO:-}" ] && [ -n "$current" ] && [ "$(slug "$current")" != "$(slug "$KIT_REPO")" ]; then
    echo "[오류] 이 PC에는 다른 저장소의 키트가 설치돼 있습니다." >&2
    echo "  지금: $current" >&2
    echo "  요청: $KIT_REPO" >&2
    echo "  바꾸려면 먼저 'kit uninstall --purge'로 지운 뒤 다시 설치하세요 (한 PC에 키트는 하나)" >&2
    exit 1
  fi
  echo "키트 레포가 이미 있습니다. 최신으로 받습니다: $dir"
  git -C "$dir" fetch --quiet --tags origin
else
  echo "키트 레포 받기: $repo_url → $dir"
  mkdir -p "$(dirname "$dir")"
  git clone --quiet "$repo_url" "$dir" || {
    echo "[오류] 저장소를 받지 못했습니다: $repo_url" >&2
    echo "  비공개 저장소면 이 저장소의 읽기 권한과 git 로그인(SSH 키 또는 Git Credential Manager)이 필요합니다" >&2
    exit 1
  }
fi
exec bash "$dir/install.sh" "$@"
