# AI가 대신 설치할 때 따를 안내

사용자가 "팀 AI 키트 설치해줘"처럼 부탁하면 **설명만 하지 말고 이 순서대로 직접 실행한다.** 명령마다 사용자 승인이 필요하면 받는다.
사용자 PC 설정을 바꾸는 단계(PATH, 자동 업데이트)는 실행 전에 무엇이 바뀌는지 한 줄로 알리고 동의를 받는다.
설치 프로그램(git, Java)을 사용자 대신 내려받지 않는다. 없으면 설치 방법을 안내하고 멈춘다.

## 0. 어느 저장소의 키트인지 정하기
- **저장소 주소 = 사용자가 준 링크의 저장소**다 (예: `https://github.com/<조직>/<저장소>`). 회사·팀마다 자기 키트 저장소가 있다
- 링크 없이 부탁했으면 이 문서가 들어 있는 저장소를 쓴다. 링크가 잘렸거나 애매하면 추측하지 말고 사용자에게 묻는다
- 이미 설치돼 있는지 확인: `git -C ~/.kit/repo remote get-url origin` (Windows: `git -C "$env:USERPROFILE\.kit\repo" remote get-url origin`)
  - 같은 저장소면 아래 순서를 그대로 진행한다 (최신으로 다시 설치됨)
  - **다른 저장소면 멈추고 알린다.** 한 PC에는 키트가 하나만 설치된다. 바꾸려면 사용자가 `kit uninstall --purge` 후 다시 설치한다
- 비공개 저장소는 사용자의 git 로그인(SSH 키, Git Credential Manager)으로 받는다. 받지 못하면 "이 저장소 읽기 권한과 git 로그인이 필요하다"고 알리고 멈춘다. **토큰·비밀번호를 대신 입력하거나 명령에 넣지 않는다**

## macOS·Linux
1. 준비물 확인: `git --version`, `java -version` (Java 8 이상)
2. 키트 받기: `git clone <저장소 주소> ~/.kit/repo` (이미 같은 저장소가 있으면 건너뜀)
3. 설치: `KIT_NO_UI=1 bash ~/.kit/repo/install.sh`
   - 사람 없이 실행되므로 PATH와 자동 업데이트 질문은 건너뛴다. 끝나면 결과의 점검 줄(오류·경고 수)을 알린다
4. PATH 등록 (동의 후): 셸 설정 파일(zsh는 `~/.zshrc`, bash는 `~/.bashrc`)에 `export PATH="$HOME/.kit/bin:$PATH"  # team-ai-kit` 한 줄 추가
5. 자동 업데이트·사용 기록 (동의 후): `~/.kit/bin/kit auto on` (`~/.claude/settings.json`에 키트 훅 추가, 백업함)
6. 마무리: `~/.kit/bin/kit list`로 설치된 스킬을 보여 주고, `~/.kit/bin/kit ui --background`로 화면을 띄운다. 설정을 바꾸지 않으니 묻지 않고 바로 실행한다. 브라우저가 열리고, 출력된 주소도 알린다 (뒤에서 계속 켜져 있으니 기다리지 않는다)

## Windows
설치 스크립트가 bash 용이라 `get.ps1`이 Git Bash를 찾아 대신 실행한다.
1. 준비물 확인 (PowerShell): `git --version`, `java -version`. git이 없으면 Git for Windows(https://git-scm.com/download/win), Java가 없으면 https://adoptium.net 안내 후 멈춘다
2. 키트 받기 (PowerShell): `git clone <저장소 주소> "$env:USERPROFILE\.kit\repo"` (이미 같은 저장소가 있으면 건너뜀)
3. 설치 (PowerShell): `$env:KIT_NO_UI = "1"; iex (Get-Content -Raw -Encoding UTF8 "$env:USERPROFILE\.kit\repo\get.ps1")`
   - `-Encoding UTF8`을 빼면 Windows 기본 PowerShell(5.1)이 한글을 깨뜨려 스크립트가 문법 오류로 멈춘다
   - 결과의 점검 줄(오류·경고 수)을 알린다. Windows는 스킬을 링크 대신 복사로 설치한다(정상)
4. PATH 등록 (동의 후, PowerShell): `[Environment]::SetEnvironmentVariable("Path", [Environment]::GetEnvironmentVariable("Path","User") + ";$env:USERPROFILE\.kit\bin", "User")`
   - 새 터미널부터 PowerShell·CMD에서 `kit` 명령을 쓸 수 있다 (`kit.cmd`)
5. 자동 업데이트·사용 기록 (동의 후): `& "$env:USERPROFILE\.kit\bin\kit.cmd" auto on`
6. 마무리: `& "$env:USERPROFILE\.kit\bin\kit.cmd" list`로 설치된 스킬을 보여 주고, `& "$env:USERPROFILE\.kit\bin\kit.cmd" ui --background`로 화면을 띄운다. 설정을 바꾸지 않으니 묻지 않고 바로 실행한다. 브라우저가 열리고, 출력된 주소도 알린다 (뒤에서 계속 켜져 있으니 기다리지 않는다)

## 공통
- 새 AI 세션부터 스킬이 적용된다고 안내한다
- 이후 업데이트는 설치한 저장소에서 받는다 (`kit sync`, 자동 업데이트). 키트 화면 설정에 "키트 저장소"로 보인다
- 설치 중 오류가 나면 오류 줄을 그대로 보여 주고, 추측으로 다른 저장소나 다른 도구를 설치하지 않는다
