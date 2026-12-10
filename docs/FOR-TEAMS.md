# 회사·팀에서 자기 키트 운영하기 (관리자용)

키트는 **저장소 하나 = 팀(회사) 하나**로 운영한다. A사와 B사는 각자 자기 저장소를 두고, 팀원 PC는 설치할 때 받은 저장소를 계속 따라간다.

```
A사 저장소 (비공개) ── A사 관리자가 승인·배포 ──▶ A사 팀원 PC
B사 저장소 (비공개) ── B사 관리자가 승인·배포 ──▶ B사 팀원 PC
```

- 스킬, 시나리오(장애 기록이 들어감), 공통 원칙이 회사마다 완전히 나뉜다
- 팀원 PC가 어느 회사 키트인지는 `~/.kit/repo`가 받아 오는 저장소 주소로 정해진다 (`kit doctor`, 화면 설정의 "키트 저장소")
- 비공개 저장소라서 그 회사 GitHub 권한이 없으면 링크를 받아도 설치되지 않는다
- 한 PC에는 키트가 하나만 설치된다. 다른 저장소로 바꾸려면 `kit uninstall --purge` 후 다시 설치한다

## 1. 저장소 만들기 (관리자, 처음 한 번)
1. 회사 GitHub 조직에 **새 비공개 저장소**를 만들고, 이 저장소를 그대로 복제해 넣는다. **포크하지 않는다**: 공개 저장소의 포크는 비공개로 바꿀 수 없어서, 나중에 넣는 회사 스킬·장애 기록이 공개된다
   ```bash
   git clone --bare https://github.com/minjae55/team-ai-kit.git
   cd team-ai-kit.git && git push --mirror git@github.com:<조직>/<저장소>.git
   cd .. && rm -rf team-ai-kit.git
   ```
   ([GitHub 저장소 복제 안내](https://docs.github.com/en/repositories/creating-and-managing-repositories/duplicating-a-repository))
2. 회사에 맞지 않는 스킬(`kit/skills/<이름>/`과 `evals/<이름>/`)을 지우고, 회사 원칙(`kit/context/AGENTS.md`)을 고친다
3. `.github/CODEOWNERS`의 승인자를 회사 GitHub 사용자·팀으로 바꾼다
4. 팀 정보를 만든다: 복제본 폴더에서 `kit team init --name "<팀 이름>" --admin "<내 닉네임>"` → `kit/team.json` 커밋·푸시. 팀원은 `kit team`과 화면 설정의 "내 팀"에서 팀 이름·관리자·팀원을 본다
5. 브랜치 보호(Settings → Branches): PR 필수, 필수 검사 `형식 검사`·`보안 검사`·`채점기·시나리오 검사`·`CLI 테스트`, 원하면 "Require review from Code Owners"
6. 첫 배포: `CHANGELOG.md` 절 → `tools/release.sh 0.1.0` → 커밋·태그 `v0.1.0` → 푸시

## 2. 팀원 설치
팀원은 AI 도구에 **회사 저장소 링크**를 주고 말하면 된다. 클론이나 명령 입력은 AI가 한다.
> 팀 AI 키트 설치해줘. https://github.com/<조직>/<저장소> 의 INSTALL-FOR-AI.md 대로 해줘

- 비공개 저장소는 팀원 PC에 git 로그인이 되어 있어야 한다 (SSH 키, 또는 Windows의 Git Credential Manager 브라우저 로그인)
- 설치 후 첫 화면에서 닉네임을 정할 때 팀 가입 요청(`team-join` 이슈)을 보낼 수 있다. 관리자는 `kit team add "<닉네임>"` 후 커밋·푸시하면 되고, 버전 태그 없이 다음 sync 때 팀원에게 보인다
- 터미널로 직접: `curl -fsSL https://raw.githubusercontent.com/minjae55/team-ai-kit/main/get.sh | KIT_REPO=<회사 저장소 주소> bash` (Windows: `$env:KIT_REPO="<주소>"; irm .../get.ps1 | iex`)

## 3. 역할 (GitHub 권한을 그대로 쓴다)
| 역할 | 할 수 있는 것 | GitHub 권한 |
|---|---|---|
| 관리자 | 스킬 승인·병합, 버전 배포, 브랜치 보호 설정 | Admin 또는 Maintain |
| 분야별 승인자 | 맡은 스킬 경로의 PR 승인 | `CODEOWNERS`에 등록 |
| 스킬 작성자 | 스킬·시나리오 PR 올리기 | Write (또는 fork 후 PR) |
| 사용자 | 설치해서 쓰기, 이슈로 피드백·가입 요청 | Read |

- `kit/team.json`의 관리자·팀원 목록은 화면에 보여 주는 용도다. 실제 권한은 위의 GitHub 권한으로 정해진다

## 4. 팀원 피드백 모으기
- 대화 중 AI의 답을 바로잡으면 AI가 **오류 아카이브** 초안(요청·AI가 한 말·실제 정답·근거)을 써서 남길지 묻는다. 확인하면 `kit archive add`로 내 PC(`~/.kit/error-archive.jsonl`)에 저장하고, 회사 저장소 이슈 양식(`.github/ISSUE_TEMPLATE/ai-wrong.yml`) 링크를 준다
- `kit ui` 활동 기록의 **"틀렸어요"** 버튼도 같은 양식을 연다(요청은 미리 채워짐, 모든 칸 수정 가능)
  - 자동으로 보내지 않는다. 팀원이 내용을 확인하고 회사 내부 정보·개인정보를 지운 뒤 직접 제출한다
- 반복 작업을 스킬로 만들자는 제안은 "스킬 제안" 이슈 양식
- 관리자는 `ai-wrong` 라벨 이슈를 시나리오로 만들어 스킬을 고친다 (AI가 초안, 정답과 확인 기준은 사람이)

## 5. 보안
| 위험 | 막는 방법 |
|---|---|
| 스킬 스크립트에 삭제·외부 실행·DB 쓰기 명령이 섞임 | `보안 검사` CI가 PR을 막는다. 일부러 둔 줄은 `kit-allow: <이유>`를 적고 리뷰어가 확인 |
| 시나리오 fixture·문서에 실제 토큰·키·비밀번호가 들어감 | 같은 검사가 토큰·키 모양(AWS, GitHub, Slack, Anthropic, OpenAI, 개인 키, JWT, 주소 속 비밀번호)을 찾는다 |
| 스킬 폴더에 `~/.ssh` 같은 곳을 가리키는 링크를 넣음 | 저장소 밖을 가리키는 링크는 CI가 막고, 팀원 PC의 `kit doctor`도 키트 폴더 밖 링크를 오류로 알린다 |
| 스크립트·설치 파일이 몰래 바뀜 | `CODEOWNERS`가 `scripts/`, 설치 스크립트, `cli/`, `dist/`, `.github/`는 관리자 리뷰를 받게 한다 |
| 배포 jar가 깨지거나 jar만 바꿔치기됨 | 배포 때 `dist/kit.jar.sha256`(지문)을 남기고, 설치·업데이트 때 비교해 다르면 바꾸지 않는다. CI(`release-check`)는 jar가 소스로 빌드한 것과 같은지 본다 |
| 업데이트로 무엇이 바뀌는지 모름 | `kit sync`·화면이 바뀐 스킬과 CHANGELOG를 먼저 보여 주고, 문제가 있으면 `kit rollback` |

**막지 못하는 것** (아직 사람이 지켜야 한다)
- 저장소 관리자 계정이 털리면 지문도 같이 바뀌므로 지문 검사로는 막을 수 없다. 관리자 계정에 2단계 인증을 켜고, 브랜치 보호를 건다
- 정규식 검사라 모양이 낯선 비밀값(사내 토큰 등)은 놓칠 수 있다. fixture는 처음부터 가짜 값으로 만든다
- 스킬 본문(`SKILL.md`)으로 AI를 속이는 지시(프롬프트 주입)는 검사하지 않는다. 리뷰어가 본문을 읽는다

## 6. 알아 둘 것 (한계)
- 회사 저장소는 복제본이라, 원본 키트의 개선(키트 프로그램·화면·공용 스킬)이 자동으로 들어가지 않는다. 원본을 원격(`upstream`)으로 추가해 필요한 변경을 병합한다
  - 새 버전·보안 수정 알림: 원본 저장소에서 **Watch → Custom → Releases**를 켠다. 릴리스 설명의 `⚠️ 주의:`는 호환이 깨지는 변경, `🔒 보안:`은 빨리 받아야 할 수정이다
  - 나중에 할 일: 키트 프로그램·공용 스킬은 원본에서, 회사 스킬은 회사 저장소에서 받아 오는 두 출처 구조
- 사용 통계·평가는 각자 PC에만 있다. 팀 단위 집계는 아직 없다
- 한 PC에서 여러 회사 프로젝트를 함께 하는 경우(프로젝트별로 다른 키트)는 지원하지 않는다
