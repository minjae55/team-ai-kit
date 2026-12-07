# team-ai-kit

> **AI에게**: 사용자가 이 저장소(또는 이 저장소를 복제한 회사·팀 저장소) 링크를 주며 설치를 부탁하면 [INSTALL-FOR-AI.md](INSTALL-FOR-AI.md)의 순서를 그대로 따른다. 설치할 저장소는 사용자가 준 링크의 저장소다. 사용자 설정을 바꾸는 단계(PATH, 자동 업데이트)는 먼저 묻는다.

**팀이 검증한 AI 스킬을 내 AI 도구(Claude Code · Codex · Gemini)에 깔고, 항상 최신으로 유지해 주는 키트예요.**

프롬프트를 복사해 붙여 넣을 필요가 없어요. 평소처럼 "이 쿼리 왜 느려?", "코드 리뷰해줘"라고 말하면, AI가 팀이 정한 순서와 기준대로 일해요.

- **같은 요청에 같은 품질**: 스킬마다 시험 문제(시나리오)가 있어요. 통과한 스킬만 배포돼요
- **설치하면 끝**: AI 도구를 열 때마다 새 버전을 알아서 받아요
- **팀으로도, 혼자서도**: 팀 저장소로 설치하면 팀 스킬과 팀원 목록을 같이 쓰고, 그냥 설치하면 개인으로 써요

---

## 시작하기

**준비물**: git, Java 8 이상(실행만 하면 돼서 JDK나 빌드 도구는 필요 없어요), AI 도구 하나(Claude Code 권장)

### 방법 1. AI에게 말로 부탁하기 (가장 쉬워요)
Claude Code(데스크톱 앱의 Code 탭 포함)에 이렇게 말하세요.
> 팀 AI 키트 설치해줘. https://github.com/minjae55/team-ai-kit 의 INSTALL-FOR-AI.md 대로 해줘

- 팀 키트를 쓰려면 위 주소 대신 **팀 관리자에게 받은 주소**를 넣으세요
- 주소 없이 "팀 AI 키트 설치해줘"라고만 하면, AI가 "팀으로 쓸래요, 개인으로 쓸래요?"라고 먼저 물어봐요

### 방법 2. 터미널에 한 줄
macOS · Linux:
```bash
curl -fsSL https://raw.githubusercontent.com/minjae55/team-ai-kit/main/get.sh | bash
```
Windows(PowerShell, Git for Windows 필요):
```powershell
irm https://raw.githubusercontent.com/minjae55/team-ai-kit/main/get.ps1 | iex
```
처음 실행하면 이렇게 물어봐요.
```
팀으로 쓸래요, 개인으로 쓸래요?
  팀: 팀 관리자에게 받은 팀 키트 저장소 주소를 붙여 넣고 Enter
  개인: 그냥 Enter (기본 키트로 설치, 나중에 팀으로 바꿀 수 있어요)
```

### 설치하면 일어나는 일
1. 스킬과 팀 공통 원칙을 AI 도구에 연결해요. 새 AI 대화부터 적용돼요
2. PATH 등록과 자동 업데이트는 **먼저 물어보고** 켜요
3. 마지막에 키트 화면(`kit ui`)이 브라우저로 열려요. 처음 열면 화면에서 부를 닉네임을 정해요

---

## 개인으로 쓰기 vs 팀으로 쓰기

**저장소 하나 = 팀 하나**예요. 어느 저장소로 설치했는지가 곧 내가 속한 팀이에요.

```
원본 키트 (minjae55/team-ai-kit) ──────────────▶ 개인 사용자들 (팀 없음)
   │
   ├─ 포크 ─▶ A팀 저장소 (A팀 관리자가 운영) ──▶ A팀 팀원들
   └─ 포크 ─▶ B팀 저장소 (B팀 관리자가 운영) ──▶ B팀 팀원들
```

| | 개인 | 팀 |
|---|---|---|
| 설치 주소 | 원본 키트 | 팀 관리자에게 받은 팀 저장소 |
| 스킬 | 원본 스킬 전부 | 팀이 고르고 고친 스킬 |
| 팀원 목록 | 없음 | `kit team`, 화면 설정 → 내 팀 |
| 오류 제출·스킬 제안이 가는 곳 | 원본 키트 저장소 | **팀 저장소** (팀 관리자가 받음) |

- 팀끼리는 섞이지 않아요. B팀의 오류 제출과 가입 요청은 B팀 저장소로만 가요
- 한 PC에는 키트를 하나만 설치할 수 있어요. 바꾸는 방법은 [자주 묻는 질문](#자주-묻는-질문)에 있어요

---

## 팀으로 쓰기

### 팀원: 팀에 들어가기
1. 팀 관리자에게 **팀 키트 저장소 주소**를 받아요
2. 그 주소로 설치해요 (방법 1에서 주소만 바꾸거나, 방법 2에서 질문에 주소를 붙여 넣기)
3. 처음 열리는 화면에서 닉네임을 정할 때 **"이 이름으로 팀 가입 요청 보내기"**가 켜져 있어요. 그대로 시작하면 관리자에게 요청이 가요
   - AI에게 "팀에 가입시켜줘"라고 하거나 `kit team join`으로도 보낼 수 있어요
4. 관리자가 받아 주면, 다음 업데이트 때 팀원 목록에 내가 보여요

내 팀 보기: AI에게 "내 팀 보여줘", 또는
```bash
kit team
```
```
팀: 결제팀
  키트 저장소: https://github.com/acme/ai-kit
  관리자: 철수 @cheolsu
  팀원 3명: 철수 @cheolsu (관리자), 영희, 민재 [나]
```
- 가입 요청을 안 보내도 팀 스킬은 그대로 쓸 수 있어요. 팀원 목록은 "누가 우리 팀인지" 보여 주는 용도예요
- 비공개 팀 저장소는 GitHub 읽기 권한이 있어야 설치돼요. 가입 요청에 GitHub 아이디를 적으면 관리자가 권한을 줄 때 써요

### 관리자: 팀 만들기 (처음 한 번)
1. 이 저장소를 팀(회사) GitHub 계정으로 **포크(fork, 복사)**해요. 회사 정보가 들어갈 거라면 **비공개**로 만드세요
2. 포크한 저장소를 내 PC에 받아요
   ```bash
   git clone https://github.com/<팀 계정>/<저장소>.git && cd <저장소>
   ```
3. 팀을 만들어요. 나는 관리자로 들어가요
   ```bash
   kit team init --name "결제팀" --admin "철수" --github cheolsu
   git add kit/team.json && git commit -m "chore: 팀 만들기" && git push
   ```
   - 다른 팀 저장소를 포크해 와서 그 팀원 목록이 들어 있다면 `--force`로 비우고 새로 만들어요
4. 팀원들에게 **저장소 주소**를 알려 주세요. 이게 설치 링크예요
5. 가입 요청 이슈(`team-join` 라벨)가 오면, 같은 폴더에서 추가하고 올려요
   ```bash
   kit team add "영희" --github younghee
   git add kit/team.json && git commit -m "chore: 팀원 추가" && git push
   ```
   - 관리자를 더 두려면 `--admin`, 빼려면 `kit team remove "영희"` (마지막 관리자는 뺄 수 없어요)
   - 팀원 목록은 버전 배포 없이 기본 브랜치에 올리기만 하면 반영돼요

팀 스킬을 고르고 고치기, 승인자 지정, 버전 배포는 [docs/FOR-TEAMS.md](docs/FOR-TEAMS.md)에 있어요.

### 원본 키트의 개선을 받으려면
포크한 저장소에는 원본의 새 스킬과 기능이 **자동으로 들어오지 않아요**. 관리자가 검토하고 받아요.
- GitHub의 팀 저장소 화면에서 **Sync fork → Update branch**를 누르고, 새 버전 태그를 붙여 배포해요
- 장점: 원본 변경을 확인한 뒤에 팀에 내보낼 수 있어요. 단점: 받지 않으면 팀은 옛 버전에 머물러요

### 팀원의 피드백이 관리자에게 오는 길
팀원 PC의 기록(사용 횟수, 평가)은 각자 PC에만 있어요. 관리자에게는 **팀 저장소 이슈**로만 와요. 모두 팀원이 "응"이라고 한 뒤에만 올라가요.

| 이슈 | 언제 생기나 | 관리자가 할 일 |
|---|---|---|
| `ai-wrong` (오류 제출) | AI가 틀린 걸 팀원이 바로잡고 "제출할까요?"에 응함 | 시나리오로 만들어 스킬을 고치고 재배포 |
| `skill-request` (스킬 제안) | "스킬 후보 찾아줘"로 반복 작업을 찾아 제안 | 스킬과 시나리오를 만들어 배포 |
| `team-join` (가입 요청) | 팀원이 가입 요청 | `kit team add` 후 푸시 |

---

## 평소에 쓰는 법

명령을 외울 필요 없어요. AI에게 말하면 AI가 대신 실행해요.

| 이렇게 말하면 | 하는 일 |
|---|---|
| "이 쿼리 왜 느려?", "응답이 느려졌어" | 맞는 팀 스킬을 골라 일해요. 끝나면 "도움됐어요? (좋음 / 별로 / 틀림)"을 한 번 물어요 |
| "아니 그게 아니라 …" (AI를 바로잡음) | AI가 오류 기록 초안을 써서 남길지, 팀에 제출할지 물어요 |
| "내 팀 보여줘" / "팀에 가입시켜줘" | `kit team` / `kit team join` |
| "키트 업데이트해줘" | `kit sync` (바뀐 내용을 요약해 줘요) |
| "키트 사용 요약 보여줘" | `kit recap` (지난 7일 어떤 스킬을 몇 번 썼는지) |
| "스킬 후보 찾아줘" | 팀 스킬 없이 반복한 일을 찾아 스킬로 제안해요 |
| "키트 화면 열어줘" | `kit ui` (업데이트, 스킬 켜기·끄기, 활동 기록, 내 팀) |
| "키트 상태 확인해줘" | `kit doctor` (아무것도 바꾸지 않고 점검만) |

자동 업데이트를 켜 두면, 몇 시간에 한 번 대화 맨 앞에 "지난 7일 키트 사용: …" 요약이 한 줄 보여요.

---

## 스킬

| 스킬 | 이렇게 말하면 | 하는 일 |
|---|---|---|
| [장애 원인 분석](kit/skills/incident-analysis/SKILL.md) | "응답이 느려졌어", "알림 왔어" | 지표 → DB → 로그 → 최근 변경 순으로 근거를 모아 원인 분석 (읽기만) |
| [쿼리 분석](kit/skills/query-analysis/SKILL.md) | "이 쿼리 왜 느려", "인덱스 추천해줘" | 실행 계획·인덱스·통계로 원인을 찾고 개선안 제안 (DB는 읽기만) |
| [코드 리뷰](kit/skills/code-review/SKILL.md) | "PR 봐줘", "머지해도 돼?" | 버그·보안·트랜잭션·N+1 문제를 근거와 함께 찾음 (코드는 안 고침) |
| [커밋·PR 작성](kit/skills/commit-pr-writer/SKILL.md) | "커밋 메시지 써줘" | 프로젝트 관례대로 커밋 메시지·PR 설명 작성 (푸시는 요청할 때만) |
| [기능 구현](kit/skills/feature-implementation/SKILL.md) | "API 만들어줘" | 개발 규칙과 비슷한 기존 기능을 따라 마이그레이션부터 테스트까지 |
| [테스트 코드 작성](kit/skills/test-code-generator/SKILL.md) | "테스트 코드 짜줘" | 기존 관례대로 JUnit 5 테스트 작성·실행, 버그를 찾으면 알림 |
| [부하 테스트 작성](kit/skills/k6-scenario-generator/SKILL.md) | "k6 시나리오 짜줘" | 기존 k6 스크립트 관례대로 작성 (실행은 사람이) |
| [성능 보고서](kit/skills/perf-report/SKILL.md) | "개선 결과 정리해줘" | 전후 측정 기록으로 "문제 → 원인 → 변경 → 결과 → 한계" 보고서 |
| [관측 환경 세팅](kit/skills/observability-setup/SKILL.md) | "모니터링 붙여줘" | 쓰던 도구를 확인하고 Actuator·Prometheus·Grafana 설정 작성 |
| [프로젝트 구조도](kit/skills/project-map/SKILL.md) | "이 프로젝트 구조 보여줘" | 코드를 읽고 구조도와 요청 흐름도(Mermaid)를 근거 위치와 함께 |

- 스킬은 모든 프로젝트에서 같아요. 프로젝트마다 다른 값(DB 종류, 지표 주소, 테스트 명령)은 각 프로젝트의 `AGENTS.md`에서 읽어요. 없으면 `kit init`으로 초안을 만들어요
- 운영 환경에는 기본적으로 **읽기만** 해요. 재시작, 배포, DB 쓰기는 사람이 승인해야 해요

---

## 지원하는 AI 도구

| 도구 | 자동 업데이트 | 확인 상태 |
|---|---|---|
| Claude Code (데스크톱 앱 Code 탭 포함) | ✅ 열 때마다 | 실사용 확인 |
| Antigravity (구글 에이전트 IDE·앱) | `kit sync`·자동 업데이트 때 함께 | 실사용 확인 (Windows) |
| Codex | `kit sync` 직접 | 문서 기준 지원 |
| Gemini CLI | `kit sync` 직접 | 문서 기준 지원 (`gemini`를 한 번 실행한 뒤 감지) |
| 웹 AI (claude.ai · ChatGPT · Gemini) | `kit export`로 올릴 묶음을 만들고, 올리기는 직접 | 내보내기만 |

키트는 자기가 만든 것만 건드려요. 같은 이름의 개인 스킬과 직접 쓴 지침은 그대로 둬요.

---

## 명령 모음

<details>
<summary>펼쳐 보기</summary>

```bash
kit ui                  # 브라우저 화면 (내 PC에서만 열림)
kit sync                # 최신 버전으로 맞추기
kit doctor              # 설치 상태 점검 (아무것도 바꾸지 않음)
kit list                # 설치된 버전과 스킬
kit team                # 내 팀(관리자·팀원) 또는 개인 사용 중
kit team join           # 팀 관리자에게 가입 요청
kit team init|add|remove   # (관리자) 팀 저장소 복제본 폴더에서 팀 정보 고치기
kit recap               # 지난 7일 스킬 사용 요약
kit rate <스킬> 좋음|별로|틀림   # 결과 평가 남기기
kit todo                # 별로·틀림 평가가 쌓인 스킬 (고칠 것)
kit archive add|send    # AI가 틀린 기록 남기기 / 팀 저장소에 제출
kit candidates          # 팀 스킬 없이 반복한 일 찾기
kit propose             # 스킬 제안 이슈 올리기
kit auto on             # 자동 업데이트 + 사용 기록 켜기 (Claude Code 훅)
kit rollback            # 업데이트 후 문제가 생기면 직전 버전으로 (해제: kit unpin)
kit init                # 지금 프로젝트의 AI 작업 지침(AGENTS.md) 초안 만들기
kit export              # 웹 AI에 올릴 스킬 묶음 만들기
kit watch --project <폴더>   # 알림을 받아 자동으로 원인 분석 (아래 참고)
kit uninstall           # 키트가 설치한 것만 제거
kit uninstall --purge   # 흔적 없이 완전 삭제 (~/.kit 폴더, 셸 설정의 PATH 줄까지)
```
gh(GitHub CLI)에 로그인돼 있으면 제출·제안·가입 요청이 바로 이슈로 올라가요. 아니면 내용이 채워진 이슈 링크를 줘요.
</details>

---

## 자주 묻는 질문

**내 대화나 기록이 어딘가로 보내지나요?**
아니요. 닉네임, 사용 기록, 평가, 오류 기록은 모두 내 PC(`~/.kit/`)에만 있어요. 밖으로 나가는 건 내가 "응"이라고 해서 올린 이슈(오류 제출·스킬 제안·가입 요청)뿐이에요. 올리기 전에 내용을 보여 주고, 회사 내부 정보는 빼고 써요.

**팀원 목록은 누가 볼 수 있나요?**
팀 저장소를 읽을 수 있는 사람이요. 저장소가 공개면 목록도 공개돼요. 회사 팀이면 비공개 저장소를 쓰고, 실명 대신 닉네임을 써도 돼요.

**개인으로 쓰다가 팀으로 바꾸고 싶어요 (또는 다른 팀으로 옮기고 싶어요)**
한 PC에는 키트가 하나만 설치돼요. `kit uninstall --purge`로 지운 뒤, 새 팀 저장소 주소로 다시 설치하세요. 화면의 설정 → 키트 삭제 → 완전 삭제와 같아요.

**팀원 목록에 내가 안 보여요**
가입 요청을 보냈는지 확인하세요(`kit team join`). 관리자가 추가하고 올린 뒤 `kit sync`(또는 다음 자동 업데이트)를 하면 보여요.

**업데이트 후에 이상해졌어요**
`kit rollback`으로 직전 버전으로 돌아가요. 고정을 풀려면 `kit unpin`.

**돈이 드나요?**
키트는 무료예요. 스킬을 쓸 때는 평소처럼 쓰는 AI 도구의 사용량(구독)이 들어요.

---

## 더 쓰기

<details>
<summary>화면에서 AI와 대화 · 바로 실행</summary>

- `kit ui`의 **AI와 대화**: 프로젝트 폴더를 고르고 입력하면 Claude Code가 그 폴더에서 팀 스킬로 일하고, 진행 과정과 답을 화면에 보여 줘요
  - 권한 단계는 보내기 전에 골라요: 읽기만(기본) / 파일 수정 허용 / 파일 수정·테스트 실행 허용
  - 어느 단계에서도 막는 것: 비밀값 파일 읽기(`.env`, `*.cnf`, `application-local*` 등), `git push`, `git reset --hard`, `rm`, `sudo`, `curl`·`wget`, 웹 접속
- 빠른 실행 타일과 스킬 예시 문장 옆 **실행**: 새 터미널 창에서 대화형 에이전트가 그 요청으로 시작해요 (macOS 터미널, Windows PowerShell)
</details>

<details>
<summary>여러 프로젝트에서 쓰기</summary>

- DB 조회 스크립트(장애 원인 분석·쿼리 분석)는 MySQL과 PostgreSQL을 지원해요. PostgreSQL은 읽기 전용·10초 제한을 서버가 강제해요
- 프로젝트마다 다른 값은 각 폴더의 `AGENTS.md`에 적어요 (`INCIDENT_DB_TYPE=mysql|postgres`, `INCIDENT_DB_*`, `PROM_URL`, 테스트 명령 등)
- `kit ui`의 **내 프로젝트**: 최근 30일 AI로 작업한 폴더를 모아 사용 현황과 작업 지침 상태를 보여 주고 고칠 점을 알려 줘요
- 홈의 시스템 현황: `PROM_URL`이 있는 프로젝트는 Spring Boot 기본 지표(p95, 처리량, 5xx 비율, DB 커넥션)를 보여 줘요. 바꾸려면 `~/.kit/ui.json`의 `"projects"`
</details>

<details>
<summary>알림 자동 분석 (kit watch)</summary>

Grafana·Alertmanager 알림이 오면 사람 없이 장애 원인 분석 스킬로 원인을 분석해 `~/.kit/alerts/`에 남기고 데스크톱 알림(선택: Slack)을 띄워요.
```bash
kit watch --project ~/work/shop --listen-all     # Grafana가 Docker 안에 있으면 --listen-all
kit watch --project <폴더> --dry-run              # AI를 부르지 않고 연결만 시험
kit watch --project ~/work/shop-a --project ~/work/shop-b   # 여러 프로젝트 (프로젝트마다 주소가 나옴)
```
- 화면에 나오는 웹훅 주소(토큰 포함)를 Grafana 연락처(contact point)의 Webhook URL로 넣어요. 토큰이 틀린 요청은 거부해요
- 안전장치: 읽기 도구와 팀 스킬의 읽기 전용 스크립트만 허용, 비밀값 파일은 읽기도 막음, 같은 알림은 30분에 한 번(`--cooldown`), 하루 최대 10번(`--max-per-day`)
- 분석 한 번마다 구독 사용량이 들어요. Slack은 웹훅 주소를 파일에 넣고 `--slack-webhook-file <경로>`
</details>

---

## 스킬을 만들거나 고치고 싶다면
- 스킬 추가·수정 방법과 시나리오 작성법: [CONTRIBUTING.md](CONTRIBUTING.md)
- 이 저장소에서 작업할 때의 규칙과 검증 명령: [AGENTS.md](AGENTS.md)
- 팀 저장소 운영(승인자, 브랜치 보호, 배포): [docs/FOR-TEAMS.md](docs/FOR-TEAMS.md)
- CLI 설계: [docs/cli-design.md](docs/cli-design.md) · 배경과 로드맵: [docs/HANDOFF.md](docs/HANDOFF.md)
- 바뀐 내용: [CHANGELOG.md](CHANGELOG.md)
