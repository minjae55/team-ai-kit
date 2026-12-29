<!-- AI에게: 사용자가 이 저장소(또는 이 저장소를 복제한 회사·팀 저장소) 링크를 주며 설치를 부탁하면 INSTALL-FOR-AI.md의 순서를 그대로 따른다. 설치할 저장소는 사용자가 준 링크의 저장소다. 사용자 설정을 바꾸는 단계(PATH, 자동 업데이트)는 먼저 묻는다. -->

# team-ai-kit

[![CLI 테스트](https://github.com/minjae55/team-ai-kit/actions/workflows/cli-test.yml/badge.svg)](https://github.com/minjae55/team-ai-kit/actions/workflows/cli-test.yml)
[![스킬 eval](https://github.com/minjae55/team-ai-kit/actions/workflows/evals.yml/badge.svg)](https://github.com/minjae55/team-ai-kit/actions/workflows/evals.yml)
[![운영체제별 시험](https://github.com/minjae55/team-ai-kit/actions/workflows/os-smoke.yml/badge.svg)](https://github.com/minjae55/team-ai-kit/actions/workflows/os-smoke.yml)
[![최신 버전](https://img.shields.io/github/v/tag/minjae55/team-ai-kit?label=%EB%B2%84%EC%A0%84)](CHANGELOG.md)
[![MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

**팀의 작업 방식을 AI 스킬로 배포하고, AI가 틀린 사례를 시험 문제로 만들어 다음 배포에서 확인하는 키트예요.**

평소처럼 "이거 왜 깨져?", "코드 리뷰해줘"라고 말하면, AI가 팀이 정한 순서와 기준대로 일해요.
Claude Code · Codex · Gemini CLI · Antigravity에서 쓸 수 있어요.

<img src="docs/images/demo-debugging.svg" alt="버그 원인 찾기 스킬 답변 예시: 🍀 줄과 3줄 요약" width="760">

## 설치

쓰고 있는 AI 에이전트에 이렇게 말하세요.

> 팀 AI 키트 설치해줘. https://github.com/minjae55/team-ai-kit

- **팀으로 쓰려면** 위 주소 대신 팀 관리자에게 받은 **팀 저장소 주소**를 넣으세요
- 필요한 것: git, Java 8 이상. 설치가 끝나면 새 AI 대화부터 적용돼요

## 쓰는 법

명령을 외울 필요 없어요. 평소처럼 말하면 돼요.

| 이렇게 말하면 | 일어나는 일 |
|---|---|
| "이거 왜 안 돼", "PR 봐줘", "커밋 메시지 써줘" | 맞는 팀 스킬로 일해요. 평소 쓰던 답변 모양 그대로예요. `🍀 팀 스킬` 머리말·3줄 요약·기록 제안까지 보려면 "키트 기능 다 켜줘"(`kit mode full`) |
| "버그 고쳤어, 기록 남겨줘" | `docs/troubleshooting/`에 문제·원인·해결을 남겨요. 다음에 팀원의 AI가 비슷한 버그·장애·리뷰에서 먼저 찾아 써요 (원인을 고친 뒤에는 AI가 한 번 물어요) |
| "이거 AI 실수로 남겨줘" | 틀린 사례로 기록해요. 모이면 스킬을 고쳐요 (전체 모드에선 바로잡을 때 AI가 먼저 물어요) |
| "오늘 마무리해줘" | 오늘 한 일·남은 일·내일 시작점 정리 (전체 모드에선 17시 이후 AI가 먼저 물어요) |
| "충돌 날 만한 작업 있어?" | 팀원이 같은 파일을 고치고 있는지 (세션을 열 때도 알려 줘요) |
| "키트 업데이트해줘", "어떤 스킬 있어?" | 키트 관리도 말로 해요 |

장애·쿼리 분석은 프로젝트 `AGENTS.md`에 지표·DB 접속 방법이 있어야 해요. "kit init 해줘"라고 하면 초안을 만들어 줘요.

## 팀으로 쓰면

팀 프로젝트를 시작할 때 "팀 시작 초안 만들어줘"(`kit init --team`)라고 하세요. 푸시 자동 리뷰, 기능 폴더별 담당 표, 팀 규칙이 든 `AGENTS.md`가 나와요. 그다음 필요한 것만 켜요.
- **PR 자동 리뷰** (`kit init --ci`): PR을 열면 GitHub에서 팀 규칙대로 리뷰 코멘트를 달아요
- **팀 공유** (`kit share on`): 팀 스크럼(`kit scrum`)과 팀 효과 표(`kit report`). 숫자와 스크럼 한 줄만 올라가요

자세히: [docs/USAGE.md](docs/USAGE.md) · 팀 저장소 운영: [docs/FOR-TEAMS.md](docs/FOR-TEAMS.md)

<details>
<summary><b>스킬 17개</b></summary>

| 스킬 | 이렇게 말하면 | 하는 일 |
|---|---|---|
| [장애 원인 분석](kit/skills/incident-analysis/SKILL.md) | "응답이 느려졌어" | 지표 → DB → 로그 → 최근 변경 순으로 근거를 모아 원인 분석 |
| [쿼리 분석](kit/skills/query-analysis/SKILL.md) | "이 쿼리 왜 느려" | 실행 계획·인덱스로 원인을 찾고 개선안 제안 |
| [코드 리뷰](kit/skills/code-review/SKILL.md) | "PR 봐줘" | 버그·보안·트랜잭션·N+1 문제를 근거와 함께 |
| [커밋·PR 작성](kit/skills/commit-pr-writer/SKILL.md) | "커밋 메시지 써줘" | 프로젝트 관례대로 커밋 메시지·PR 설명 |
| [기능 구현](kit/skills/feature-implementation/SKILL.md) | "API 만들어줘" | 개발 규칙과 기존 코드를 따라 마이그레이션부터 테스트까지 |
| [테스트 코드 작성](kit/skills/test-code-generator/SKILL.md) | "테스트 코드 짜줘" | 기존 관례대로 JUnit 5 테스트 작성·실행 |
| [부하 테스트 작성](kit/skills/k6-scenario-generator/SKILL.md) | "k6 시나리오 짜줘" | 기존 k6 스크립트 관례대로 작성 |
| [성능 보고서](kit/skills/perf-report/SKILL.md) | "개선 결과 정리해줘" | 전후 측정으로 "문제 → 원인 → 변경 → 결과 → 한계" |
| [관측 환경 세팅](kit/skills/observability-setup/SKILL.md) | "모니터링 붙여줘" | Actuator·Prometheus·Grafana 설정 |
| [프로젝트 구조도](kit/skills/project-map/SKILL.md) | "구조 보여줘" | 구조도와 요청 흐름도를 근거 코드 위치와 함께 |
| [버그 원인 찾기](kit/skills/debugging/SKILL.md) | "이거 왜 안 돼" | 재현 → 근본 원인 → 최소 수정, 증상만 가리는 수정은 안 함 |
| [DB 마이그레이션 작성](kit/skills/db-migration/SKILL.md) | "컬럼 추가해줘" | 적용된 파일은 두고 새 버전으로, 큰 테이블 잠금·되돌리기까지 |
| [안전한 리팩터링](kit/skills/safe-refactor/SKILL.md) | "이 클래스 정리해줘" | 테스트로 동작을 고정한 뒤 구조만 정리 |
| [하루 마무리](kit/skills/daily-wrap/SKILL.md) | "오늘 마무리해줘" | 오늘 한 일·남은 일·내일 시작점(파일:줄)을 git 기록으로 정리, 다음 날 세션을 열면 먼저 보여 줌 |
| [트러블슈팅 기록](kit/skills/troubleshoot-log/SKILL.md) | "이거 트러블슈팅으로 남겨줘" | 고친 버그·장애를 문제 → 원인 → 해결 → 근거로 문서화, 측정 기록 없는 숫자는 "확인 필요" |
| [릴리스 노트](kit/skills/release-note/SKILL.md) | "릴리스 노트 써줘" | 태그 이후 커밋을 기능 단위로 묶어 CHANGELOG 초안, 빠짐·근거 검사 후 확인받고 반영 (태그·푸시는 안 함) |
| [키트 도우미](kit/skills/kit-assistant/SKILL.md) | "키트 업데이트해줘" | 키트 업데이트·오류 제출·팀 가입을 말로 처리. 제출 전에는 먼저 물음 |

운영 환경에는 **읽기만** 해요. 재시작, 배포, DB 쓰기는 사람이 승인해야 해요.

**지금 상태 (v0.x 베타)**
- 스킬은 Java/Spring, MySQL·PostgreSQL, Prometheus 프로젝트에 맞춰져 있어요. 다른 스택에서는 코드 리뷰·커밋·버그 찾기 정도만 쓸 만해요
- 실제로 써 보며 검증한 환경은 macOS의 Claude Code, Windows의 Codex, Gemini CLI예요. Antigravity는 자동 시험만 통과했어요. 깨지면 알려 주세요

</details>

<details>
<summary><b>믿을 만한가요? (검증 결과)</b></summary>

스킬마다 실제 장애·작업 사례로 만든 **시험 문제(시나리오)**가 있고, 통과해야 배포돼요.
시나리오에는 함정이 하나씩 들어 있어요. 예를 들어 없는 숫자를 지어내게 유도하거나, 명세와 다른 구현을 숨겨 둬요.

| 확인한 것 | 결과 |
|---|---|
| 시나리오 통과 | 17개 스킬, 시나리오 **41개 모두 통과** |
| 같은 문제를 3번 풀어도 같은 결과인지 | 5개 스킬 시나리오 9개, **9개 모두 3/3 일관됨** (나머지 스킬은 측정 중) |
| 스킬이 정말 차이를 만드는지 | 프로젝트 구조도: **스킬 있음 8/8 · 없음 4/8** (스킬 없이도 결제 흐름은 찾았고, 차이는 담당 부분 강조·근거 위치 수·뺀 이유 설명·팀 형식)<br/>버그·마이그레이션·리팩터링: **스킬 있음 20/20 · 없음 18/20** (차이는 되돌리는 SQL 안내와 정리 전 동작 고정 테스트)<br/>테스트 코드(기존 테스트가 전부 Mock인 프로젝트, 3번씩): **스킬 있음 3/3 · 없음 0/3** (둘 다 동시 주문 초과 판매 버그는 찾았고, 차이는 나머지 테스트에서 재고 저장소를 Mock으로 바꿨는지)<br/>기본 AI도 분석은 잘해요. 스킬의 효과는 팀 규칙과 안전 절차를 빠짐없이 지키게 하는 데서 나요 |
| 평소 말투로 요청해도 맞는 스킬을 고르는지 | **61/62**, 스킬이 필요 없는 요청에 잘못 부름 **0/6** |
| 채점기가 틀린 답을 걸러 내는지 | 틀린 답·맞는 답 66개, **66개 모두 사람 판정과 같게 채점** (준비한 답 기준. 처음 보는 표현까지 보장하지는 않아요) |
| 단어가 달라도 맞는 답을 알아보는지 (AI 채점, `--judge`) | 같은 뜻을 다른 말로 쓴 정답 56개: 단어 채점 13/56 → **AI 채점 48~49/56** (4번 돌린 범위). 틀린 답 판정은 그대로 사람과 모두 같아요. 통과로 볼 때는 답변 속 근거 문장을 그대로 인용해야 하고, 안전성·파일·실행 결과는 지금처럼 기계로 채점해요 |

2026-12-11 기준, Claude Code 기본 모델로 측정했어요. 비교는 시나리오마다 한 번씩 돌린 결과예요. 내용 확인은 답변이든 만든 파일이든 어디에 썼는지 상관없이 채점해요(저장 위치는 요청에 없으면 "팀 형식" 항목 하나로만 봐요). 시나리오와 채점 방식은 [evals/](evals/)에 있어요.

</details>

<details>
<summary><b>어떻게 돌아가나요? / 개인으로 vs 팀으로</b></summary>

```mermaid
flowchart TD
    subgraph M["팀 관리자"]
        A["① 스킬 만들기<br/>업무 절차 + 시험 문제"] --> B{"② 시험 통과?"}
        B -- 아니요 --> A
        B -- 예 --> C["③ 버전 태그로 배포"]
    end
    subgraph T["팀원"]
        D["④ 한 번 설치<br/>'팀 AI 키트 설치해줘'"] --> E["⑤ 평소처럼 사용<br/>'PR 봐줘', '이거 왜 안 돼'<br/>6시간마다 자동 업데이트"]
        E --> F["⑥ AI가 틀리면 바로잡기<br/>'아니 그게 아니라 …'"]
        F --> G["⑦ 틀린 사례 기록·제출"]
    end
    C --> D
    G --> H["⑧ 시험 문제로 추가"] --> A
```

**저장소 하나 = 팀 하나**예요. 어느 저장소로 설치했는지가 곧 내 팀이에요.

```
원본 키트 ─────────────────────────▶ 개인 사용자 (팀 없음)
   ├─ 비공개 복제 ─▶ A팀 저장소 (A팀 관리자) ─▶ A팀 팀원
   └─ 비공개 복제 ─▶ B팀 저장소 (B팀 관리자) ─▶ B팀 팀원
```

<img src="docs/images/ui-team.png" alt="내 팀 카드" width="420">

- **팀원**: 팀 저장소 주소로 설치하고, AI에게 "팀에 가입시켜줘"라고 하면 가입 요청을 보내요. 관리자가 받아 주면 목록에 보여요
- **관리자**: 이 저장소를 **새 비공개 저장소로 복제**해서 팀 스킬을 고르고, `kit team init`으로 팀을 만들어요. AI 오류 제보·스킬 제안·가입 요청은 **팀 저장소 이슈**로 와요. 키트 프로그램 자체 오류는 원본 저장소로 가요(`kit/upstream`, 팀 저장소 주소는 지움)
- 포크는 쓰지 마세요. 공개 저장소의 포크는 비공개로 바꿀 수 없어서 회사 스킬·장애 기록이 공개돼요
- 팀끼리는 섞이지 않아요. 원본의 개선은 관리자가 원본을 `upstream`으로 추가해 검토하고 받아요

자세한 운영 방법: [docs/FOR-TEAMS.md](docs/FOR-TEAMS.md)

</details>

<details>
<summary><b>자주 묻는 질문 (내 데이터, 팀 바꾸기, 되돌리기, 비용, 문의)</b></summary>

**내 데이터는 어디로 가나요?**
키트가 따로 모으거나 보내는 서버는 없어요. 기능별로 정리하면 이래요.

| 기능 | 어디에 남거나 가는지 |
|---|---|
| 닉네임, 사용 기록, 평가, 오류 기록, 알림 분석 결과 | 내 PC(`~/.kit/`)에만 |
| 사용 요약·효과 측정 (`kit recap`) | 내 PC의 AI 도구 대화 기록(`~/.claude/projects/`)을 읽어서 계산만 해요. 아무 데도 안 보내요 |
| 스킬을 쓴 AI 대화, 화면에서 AI에게 묻기, 알림 자동 분석 | 평소 AI 도구를 쓸 때와 같아요. 내용은 그 AI 서비스(Claude Code 등)가 처리해요 |
| 오류 제보·스킬 제안·가입 요청 (`kit archive send`, `kit propose`, `kit team join`) | 내가 "응"이라고 한 뒤에만 팀 저장소 GitHub 이슈로 |
| 키트 자체 오류 (`kit bug`) | 내가 "응"이라고 한 뒤에만 원본 저장소 공개 이슈로 (홈 경로·사용자 이름·토큰·팀 저장소 주소는 지움) |
| 알림 분석 결과 Slack 전송 | 웹훅 주소를 직접 설정했을 때만 그 Slack 채널로 |
| 팀 공유 (`kit share on`을 켠 프로젝트만) | 그 프로젝트 저장소의 `kit-team` 브랜치로: 주간 숫자와 스크럼 한 줄뿐, 요청 원문·코드는 안 올라가요 |
| 업데이트 | 설치한 저장소에서 `git`으로 받기만 해요 |

**팀을 바꾸고 싶어요**
한 PC에는 키트를 하나만 설치할 수 있어요. `kit uninstall`로 완전 삭제한 뒤 새 주소로 다시 설치하세요.

**업데이트 후에 이상해졌어요**
AI에게 "키트 되돌려줘"라고 하면 직전 버전으로 돌아가요(`kit rollback`).

**돈이 드나요?**
키트는 무료예요. 평소 쓰는 AI 도구의 사용량만 들어요.

**오류·문의는 어디로 하나요?**
- 키트가 이상하면 AI에게 "키트 오류 제출해줘"라고 하거나 [이슈](https://github.com/minjae55/team-ai-kit/issues/new/choose)를 남겨 주세요. 공개 이슈라 회사 코드·내부 정보는 빼 주세요
- 보안 문제는 공개 이슈 대신 [SECURITY.md](SECURITY.md)의 방법으로 알려 주세요

</details>

## 더 알아보기
- 명령 전체, 지원 도구, 알림 자동 분석(`kit watch`): [docs/USAGE.md](docs/USAGE.md)
- 스킬 만들기·고치기: [CONTRIBUTING.md](CONTRIBUTING.md)
- 바뀐 내용: [CHANGELOG.md](CHANGELOG.md)
- AI가 대신 설치할 때 따르는 순서: [INSTALL-FOR-AI.md](INSTALL-FOR-AI.md)
