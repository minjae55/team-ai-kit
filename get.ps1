# team-ai-kit 한 줄 설치 (Windows PowerShell)
#   irm https://raw.githubusercontent.com/minjae55/team-ai-kit/main/get.ps1 | iex
# 회사·팀 키트 저장소에서 받으려면: $env:KIT_REPO = "<저장소 주소>"; irm .../get.ps1 | iex
#   (비공개 저장소는 git 로그인이 필요하다. Git for Windows의 Git Credential Manager가 브라우저 로그인 창을 띄운다)
# 키트 레포를 %USERPROFILE%\.kit\repo 에 git으로 받고(이미 있으면 최신으로), Git Bash로 install.sh 를 실행한다.
# 설치 끝에 키트 화면(kit ui)을 연다. 열지 않으려면: $env:KIT_OPEN_UI = "0"; irm .../get.ps1 | iex
# AI가 대신 설치하면 $env:KIT_NONINTERACTIVE = "1": 질문 없이 설치한다 (install.sh 도 이 값을 물려받아 PATH·자동 업데이트를 건너뜀)
$ErrorActionPreference = 'Stop'
function Fail($msg) { Write-Host "[오류] $msg" -ForegroundColor Red; exit 1 }
function Slug($url) { ($url.Trim() -replace '\.git$', '' -replace '/$', '') -replace '^.*[:/]([^/:]+)/([^/]+)$', '$1/$2' }

if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    Fail "git이 필요합니다. https://git-scm.com/download/win 에서 Git for Windows를 설치한 뒤 다시 실행하세요"
}
if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
    Fail "Java 8 이상이 필요합니다. https://adoptium.net 에서 설치한 뒤 다시 실행하세요"
}

# Git Bash 찾기 (WSL 의 bash.exe 와 헷갈리지 않게 Git 설치 폴더의 bash.exe 만)
$gitRoot = Split-Path (Split-Path (Get-Command git).Source -Parent) -Parent
$candidates = @(
    (Join-Path $gitRoot 'bin\bash.exe'),
    "$env:ProgramFiles\Git\bin\bash.exe",
    "${env:ProgramFiles(x86)}\Git\bin\bash.exe",
    "$env:LOCALAPPDATA\Programs\Git\bin\bash.exe"
)
$bash = $candidates | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $bash) { Fail "Git Bash(bash.exe)를 찾지 못했습니다. Git for Windows를 설치한 뒤 다시 실행하세요" }

# 키트 레포 받기 (git 인증을 그대로 쓰므로 비공개 저장소도 된다)
$dir = Join-Path $env:USERPROFILE '.kit\repo'
# 처음 설치이고 저장소를 정하지 않았으면 팀으로 쓸지 개인으로 쓸지 묻는다 (사람이 실행할 때만)
if (-not $env:KIT_REPO -and $env:KIT_NONINTERACTIVE -ne '1' -and -not (Test-Path (Join-Path $dir '.git')) -and [Environment]::UserInteractive -and -not [Console]::IsInputRedirected) {
    Write-Host "팀으로 쓸래요, 개인으로 쓸래요?"
    Write-Host "  팀: 팀 관리자에게 받은 팀 키트 저장소 주소를 붙여 넣고 Enter"
    Write-Host "  개인: 그냥 Enter (기본 키트로 설치, 나중에 팀으로 바꿀 수 있어요)"
    $teamRepo = (Read-Host "  ").Trim()
    if ($teamRepo) { $env:KIT_REPO = $teamRepo; Write-Host "팀 키트로 설치합니다: $teamRepo" } else { Write-Host "개인으로 설치합니다" }
}
$repoUrl = if ($env:KIT_REPO) { $env:KIT_REPO } else { 'https://github.com/minjae55/team-ai-kit.git' }
if (Test-Path (Join-Path $dir '.git')) {
    $current = (& git -C $dir remote get-url origin 2>$null)
    if ($env:KIT_REPO -and $current -and ((Slug $current) -ne (Slug $env:KIT_REPO))) {
        Fail "이 PC에는 다른 저장소의 키트가 설치돼 있습니다. 지금: $current / 요청: $($env:KIT_REPO). 바꾸려면 먼저 'kit uninstall --purge'로 지운 뒤 다시 설치하세요"
    }
    Write-Host "키트 레포가 이미 있습니다. 최신으로 받습니다: $dir"
    & git -C $dir fetch --quiet --tags origin
} else {
    Write-Host "키트 레포 받기: $repoUrl → $dir"
    New-Item -ItemType Directory -Force -Path (Split-Path $dir -Parent) | Out-Null
    & git clone --quiet $repoUrl $dir
    if ($LASTEXITCODE -ne 0) {
        Fail "저장소를 받지 못했습니다: $repoUrl (비공개 저장소면 읽기 권한과 git 로그인이 필요합니다)"
    }
}

Write-Host "Git Bash로 설치를 진행합니다: $bash"
$openUi = if ($env:KIT_OPEN_UI) { "KIT_OPEN_UI=$($env:KIT_OPEN_UI) " } else { "" }
# HOME이 Cygwin 폴더 등으로 잡혀 있어도 위에서 받은 Windows 사용자 폴더의 키트를 설치한다 (이 실행에서만, 환경 변수는 그대로)
& $bash -lc ($openUi + 'export HOME="$(cygpath -u "$USERPROFILE")"; bash "$HOME/.kit/repo/install.sh"')
$code = $LASTEXITCODE
if ($code -eq 0) {
    $kitBin = Join-Path $env:USERPROFILE '.kit\bin'
    Write-Host ""
    Write-Host "설치 끝. PowerShell·CMD 에서도 kit 명령을 쓰려면 사용자 PATH 에 다음 폴더를 추가하세요: $kitBin"
    Write-Host "  (AI 가 설치 중이면, 사용자에게 먼저 묻고 추가한다)"
}
exit $code
