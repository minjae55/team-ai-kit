# AI가 대신 설치할 때 따를 안내

사용자가 "팀 AI 키트 설치해줘"처럼 부탁하면 **설명만 하지 말고 이 순서대로 직접 실행한다.** 명령마다 사용자 승인이 필요하면 받는다.
사용자 PC 설정을 바꾸는 단계(PATH, 자동 업데이트)는 실행 전에 무엇이 바뀌는지 한 줄로 알리고 동의를 받는다.
설치 프로그램(git, Java)을 사용자 대신 내려받지 않는다. 없으면 설치 방법을 안내하고 멈춘다.

## 0. 어느 저장소의 키트인지 정하기
- **저장소 주소 = 사용자가 준 링크의 저장소**다 (예: `https://github.com/<조직>/<저장소>`). 회사·팀마다 자기 키트 저장소가 있다
- 링크 없이 부탁했으면 먼저 한 번 묻는다: "팀으로 쓸래요, 개인으로 쓸래요? 팀이면 팀 관리자에게 받은 팀 키트 저장소 주소를 알려 주세요"
  - 팀 주소를 주면 그 저장소, 개인이면 이 문서가 들어 있는 저장소를 쓴다
  - 링크가 잘렸거나 애매하면 추측하지 말고 다시 묻는다
- 이미 설치돼 있는지 확인: `git -C ~/.kit/repo remote get-url origin` (Windows: `git -C "$env:USERPROFILE\.kit\repo" remote get-url origin`)
  - 같은 저장소면 아래 순서를 그대로 진행한다 (최신으로 다시 설치됨)
  - **다른 저장소면 멈추고 알린다.** 한 PC에는 키트가 하나만 설치된다. 바꾸려면 사용자가 `kit uninstall --purge` 후 다시 설치한다
- 비공개 저장소는 사용자의 git 로그인(SSH 키, Git Credential Manager)으로 받는다. 받지 못하면 "이 저장소 읽기 권한과 git 로그인이 필요하다"고 알리고 멈춘다. **토큰·비밀번호를 대신 입력하거나 명령에 넣지 않는다**

## macOS·Linux
1. 준비물 확인: `git --version`, `java -version` (Java 8 이상)
2. 키트 받기: `git clone <저장소 주소> ~/.kit/repo` (이미 같은 저장소가 있으면 건너뜀)
3. 설치: `KIT_NONINTERACTIVE=1 bash ~/.kit/repo/install.sh`
   - `KIT_NONINTERACTIVE=1`을 꼭 붙인다. AI 도구의 셸은 터미널처럼 보여서, 빼면 스크립트가 PATH·자동 업데이트를 `[y/N]`으로 묻고 대답을 기다리며 멈춘다. 붙이면 두 질문을 건너뛰고, 아래 4·5단계에서 채팅으로 동의를 받아 켠다
   - 끝나면 결과의 점검 줄(오류·경고 수)을 알린다
4. PATH 등록 (동의 후): 셸 설정 파일(zsh는 `~/.zshrc`, bash는 `~/.bashrc`)에 `export PATH="$HOME/.kit/bin:$PATH"  # team-ai-kit` 한 줄 추가
5. 자동 업데이트·팀 기능 (동의 후): `~/.kit/bin/kit auto on` (6시간마다 업데이트하는 운영체제 예약 작업(launchd·crontab)을 등록하고, Claude Code가 있으면 `~/.claude/settings.json`에 키트 훅 추가, 백업함). 팀 기능(푸시 자동 리뷰, 작업 충돌 알림, 아침 메모, 느린 쿼리 자동 감시)도 이 훅으로 돌아서, 끄면 함께 꺼진다고 알리고 묻는다
6. 마무리: `~/.kit/bin/kit list`로 설치된 스킬을 보여 준다. 키트 화면은 설치 스크립트가 끝에 띄운다. 다음부터는 Spotlight·Launchpad의 '팀 AI 키트' 앱으로 열 수 있다고 알린다 (다시 띄우려면 `~/.kit/bin/kit ui --background`)

## Windows
설치 스크립트가 bash 용이라 `get.ps1`이 Git Bash를 찾아 대신 실행한다.
1. 준비물 확인 (PowerShell): `git --version`, `java -version`. git이 없으면 Git for Windows(https://git-scm.com/download/win), Java가 없으면 https://adoptium.net 안내 후 멈춘다
2. 키트 받기 (PowerShell): `git clone <저장소 주소> "$env:USERPROFILE\.kit\repo"` (이미 같은 저장소가 있으면 건너뜀)
3. 설치 (PowerShell): `$env:KIT_NONINTERACTIVE = "1"; iex (Get-Content -Raw -Encoding UTF8 "$env:USERPROFILE\.kit\repo\get.ps1")`
   - `$env:KIT_NONINTERACTIVE = "1"`을 꼭 붙인다. 빼면 설치 스크립트가 자동 업데이트를 `[Y/n]`으로 묻고 대답을 기다리며 멈춘다. 붙이면 질문을 건너뛰고, 아래 4·5단계에서 채팅으로 동의를 받아 켠다
   - `-Encoding UTF8`을 빼면 Windows 기본 PowerShell(5.1)이 한글을 깨뜨려 스크립트가 문법 오류로 멈춘다
   - 결과의 점검 줄(오류·경고 수)을 알린다. Windows는 스킬을 링크 대신 복사로 설치한다(정상)
4. PATH 등록 (동의 후, PowerShell): `[Environment]::SetEnvironmentVariable("Path", [Environment]::GetEnvironmentVariable("Path","User") + ";$env:USERPROFILE\.kit\bin", "User")`
   - 새 터미널부터 PowerShell·CMD에서 `kit` 명령을 쓸 수 있다 (`kit.cmd`)
5. 자동 업데이트·팀 기능 (동의 후): `& "$env:USERPROFILE\.kit\bin\kit.cmd" auto on` (6시간마다 업데이트하는 작업 스케줄러 작업을 등록하고, Claude Code가 있으면 키트 훅 추가). 팀 기능(푸시 자동 리뷰, 작업 충돌 알림, 아침 메모, 느린 쿼리 자동 감시)도 이 훅으로 돌아서, 끄면 함께 꺼진다고 알리고 묻는다
6. 마무리: `& "$env:USERPROFILE\.kit\bin\kit.cmd" list`로 설치된 스킬을 보여 준다. 키트 화면은 설치 스크립트가 끝에 띄운다. 다음부터는 시작 메뉴의 '팀 AI 키트'로 열 수 있다고 알린다 (다시 띄우려면 `& "$env:USERPROFILE\.kit\bin\kit.cmd" ui --background`)

## 공통
- 새 AI 세션부터 스킬이 적용된다고 안내한다
- 끝나면 `~/.kit/bin/kit team`으로 팀(팀 이름·관리자·팀원) 또는 "개인으로 쓰는 중"을 보여 준다. 팀 저장소인데 사용자가 팀원 목록에 없으면 "팀 가입을 요청할까요? (팀 저장소에 이슈로 올라가요)"라고 한 번 묻고, "응"이면 `kit team join`
- 이후 업데이트는 설치한 저장소에서 받는다 (`kit sync`, 자동 업데이트). `kit doctor`에 "키트 저장소"로 보인다
- 설치 중 오류가 나면 오류 줄을 그대로 보여 주고, 추측으로 다른 저장소나 다른 도구를 설치하지 않는다
- 그다음 "키트 오류를 제출할까요? (키트 저장소에 공개 이슈로 올라가요)"라고 한 번 묻는다. "응"이면 kit 실행 파일이 이미 있으면 `~/.kit/bin/kit bug --what "설치 중" --error "(오류 줄)"`, 아직 없으면 `<저장소 웹 주소>/issues/new?template=bug.yml` 링크와 붙여 넣을 내용(OS, 하던 단계, 오류 줄. 개인 경로는 ~로)을 알려 준다
