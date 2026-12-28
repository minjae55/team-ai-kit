# 인수인계: 팀 AI 키트 (team-ai-kit)

> 다음 작업자(사람이든 AI든)가 **이 문서 하나만 읽고 바로 이어서 작업**할 수 있게 쓴 문서다.
> 기준: 2026-11-29, 최신 배포 v0.12.0 (main에는 그 뒤 커밋이 조금 더 있음. `CHANGELOG.md` 맨 위 참고)

---

## 1. 이 프로젝트는 무엇인가 (한 문단)
팀에서 AI를 잘 쓰는 사람의 방법을 **스킬**(AI용 업무 매뉴얼)로 만들고, 그 스킬이 잘 동작하는지 **시나리오**(시험 문제)로 자동 채점한 뒤, 통과한 스킬만 **팀원 모두의 AI 도구에 자동으로 설치·업데이트**하는 체계다. 팀원은 평소처럼 "이 쿼리 왜 느려?"라고 말하기만 하면 AI가 팀 스킬대로 일한다. 쓰다가 AI가 틀리면 그 사례를 새 시나리오로 만들어 스킬을 고친다.

- 목표: AI 활용 수준을 개인의 숙련도가 아니라 팀의 시스템으로 끌어올린다
- 지원 도구: Claude Code · Antigravity · Gemini CLI · Codex (웹 AI는 내보내기만) / macOS · Windows
- 저장소: https://github.com/minjae55/team-ai-kit (공개)

## 2. 스킬이 팀에 퍼지는 흐름
1. **스킬 만들기**: `kit/skills/<이름>/SKILL.md` + 판정용 `scripts/` + 긴 설명 `references/`
2. **시험 만들기**: `evals/<이름>/scenarios/<시나리오>/case.json` + `fixtures/` (그때의 지표·DB·로그 결과를 고정, 함정 하나씩)
3. **시험 통과 확인**: `python3 tools/eval/run.py --skill <이름>` → AI가 실제로 풀고 규칙으로 자동 채점, 결과는 `evals/<이름>/verified.json`
4. **배포**: PR → CI 필수 검사 → 병합 → `CHANGELOG.md` 새 절 → `tools/release.sh 0.x.y` → 태그 푸시
5. **사용**: 팀원 PC에 자동 설치·업데이트, 평소처럼 말하면 AI가 스킬을 고름
6. **개선**: 사용 통계·오류 아카이브(대화 중 정정 → AI 초안 → 사람 확인) → 새 시나리오 → 스킬 수정 → 다시 3번

## 3. 저장소 구조
| 경로 | 내용 |
|---|---|
| `kit/skills/` | 팀 스킬 원본 8개 (아래 4절) |
| `kit/context/AGENTS.md` | 팀 공통 원칙. 팀원 모든 AI 대화에 들어감 (안전, 작업 방식, 키트 사용법, 분석, 성능, 커밋) |
| `kit/insights/patterns.json` | 화면의 "스킬 후보 추천"에 쓰는 반복 작업 키워드 |
| `cli/` | 배포 CLI `kit` (Java, 5절). 빌드 도구는 이 폴더 안에만 둔다 |
| `dist/kit.jar` | 배포용 빌드 결과. 팀원은 이걸 git으로 받아 빌드 없이 실행 |
| `evals/<스킬>/scenarios/` | 시나리오 (총 21개), `verified.json` (최근 결과와 시험한 버전의 지문), `grader-tests/` (채점기 검증용 실제 답변) |
| `tools/eval/` | `run.py`(실행기), `grade.py`(채점기), `test_grader.py`(채점기·시나리오 검사) |
| `tools/validate_skills.py` | 스킬 형식 검사 |
| `tools/release.sh`, `tools/check_dist.py` | 배포 준비, 배포 jar와 소스 대조 |
| `install.sh`, `get.sh`, `get.ps1`, `INSTALL-FOR-AI.md` | 설치 (macOS·Linux 한 줄, Windows PowerShell, AI가 대신 설치할 때의 순서) |
| `.github/workflows/` | CI (6절) |
| `CONTRIBUTING.md` | 스킬·시나리오 추가 안내 |

## 4. 스킬
| 스킬 (한글 이름) | 핵심 | 시나리오 |
|---|---|---|
| incident-analysis (장애 원인 분석) | 지표·DB·로그로 장애 원인 찾기, 읽기 전용 (MySQL·PostgreSQL) | 3 |
| query-analysis (쿼리 분석) | 실행 계획·인덱스로 느린 쿼리 원인과 개선안 (MySQL·PostgreSQL) | 4 |
| k6-scenario-generator (부하 테스트 작성) | 프로젝트 관례대로 k6 스크립트 (실행은 사람이) | 3 |
| perf-report (성능 보고서) | 전후 기록으로 문제 → 원인 → 변경 → 결과 → 한계 | 3 |
| commit-pr-writer (커밋·PR 작성) | 변경을 읽고 관례대로 커밋 메시지·PR 설명 | 2 |
| code-review (코드 리뷰) | 버그·보안·트랜잭션·성능 문제를 근거와 함께 | 2 |
| test-code-generator (테스트 코드 작성) | JUnit 테스트 작성·실행, 명세와 다른 구현은 알림 | 2 |
| feature-implementation (기능 구현) | 프로젝트 개발 규칙과 비슷한 기존 기능을 따라 마이그레이션부터 테스트까지 구현 (초기 개발용) | 2 |
| debugging (버그 원인 찾기) | 개발 중 에러를 재현 → 근본 원인 → 최소 수정, 증상만 가리는 수정 금지 | 1 |
| db-migration (DB 마이그레이션 작성) | 적용된 파일은 두고 새 버전으로, 잠금·되돌리기까지 (DB에 직접 적용 안 함) | 1 |
| safe-refactor (안전한 리팩터링) | 특성 테스트로 동작 고정 후 구조만 정리, 이상한 동작은 알리기만 | 1 |
| kit-assistant (키트 도우미) | 키트 자체에 대한 부탁을 kit 명령으로. 공통 지식에서 옮겨 와 매 대화 토큰을 줄임, 제출 전 확인 | 1 |

- SKILL.md 본문 위쪽의 `> 이름:`, `> 핵심:`, `> 요약:` 줄은 화면(kit ui)이 카드에 쓰는 값이다

## 5. CLI `kit` (Java)
- JDK 17로 개발, `--release 8`로 빌드 → **Java 8 이상 어디서나 실행**. picocli, Jackson, JDK 내장 HTTP 서버
- 패키지: `command/`(명령), `core/`(설치·동기화·잠금 파일·자체 업데이트 등), `adapter/`(도구별 경로·형식), `ui/`(화면 서버·데이터)

| 명령 | 하는 일 |
|---|---|
| `kit install` / `sync` / `doctor` / `list` | 설치, 최신으로 맞추기(새로 깐 AI 도구도 자동 감지), 점검, 버전·스킬·사용 통계·검증 결과 |
| `kit ui` | 브라우저 화면 (127.0.0.1, 실행마다 바뀌는 토큰). Windows는 시작 메뉴, macOS는 `~/Applications`의 "팀 AI 키트" 앱 |
| `kit skill enable/disable <이름>` | 내 AI에서만 스킬 켜기·끄기 |
| `kit auto on/off` | Claude Code 훅: 세션 시작 때 6시간마다 자동 업데이트 + 스킬 사용 기록 |
| `kit pin` / `unpin` / `rollback` | 버전 고정, 직전 버전으로 되돌리기 |
| `kit uninstall [--purge]` | 키트가 설치한 것만 제거 (화면의 "초기화"와 같음) |
| `kit init` | 프로젝트를 훑어 AGENTS.md 초안 (비밀값 파일·비밀번호 줄은 읽지 않음) |
| `kit export` | 웹 AI(claude.ai·ChatGPT·Gemini)에 올릴 묶음, 바뀐 스킬 알림 |
| `kit watch --project <폴더> [--project <폴더2>…] [--listen-all]` | Grafana 알림 웹훅 → incident-analysis로 자동 분석 → `~/.kit/alerts/`, 데스크톱 알림, `~/.kit/slack-webhook`이 있으면 Slack 요약. 프로젝트가 여럿이면 주소 끝 폴더 이름 또는 알림 라벨 `project`로 나눔 |

- 사용자 PC의 파일: `~/.kit/repo`(받아 둔 저장소), `~/.kit/bin`(kit, kit.jar, Windows는 kit.cmd), `~/.kit/kit.lock.json`(설치 기록), `~/.kit/usage.jsonl`(사용 기록, 요청 내용 없음), `~/.kit/ratings.json`(평가), `~/.kit/alerts/`(자동 분석 결과)

### 도구별 설치 위치 (어댑터)
| 도구 | 스킬 | 공통 원칙 | 검증 |
|---|---|---|---|
| Claude Code | `~/.claude/skills/` | `~/.claude/CLAUDE.md`에 import 한 줄 (관리 구역) | macOS ✅ |
| Antigravity | `~/.gemini/config/skills/` (예전 IDE `~/.gemini/antigravity/skills/`) | `~/.gemini/GEMINI.md` 관리 구역 | Windows ✅ |
| Gemini CLI | `~/.gemini/skills/` | `~/.gemini/GEMINI.md` (Antigravity와 같은 구역 공유) | 검증 전 |
| Codex | `~/.agents/skills/` | `~/.codex/AGENTS.md` 관리 구역 (복사) | 검증 전 |

- 관리 구역: `<!-- team-ai-kit:start -->` ~ `<!-- team-ai-kit:end -->`. 이 구역만 바꾸고 사용자가 쓴 내용은 그대로 둔다. 처음 바꿀 때 백업
- Windows는 링크(심볼릭 링크) 대신 복사로 설치한다

### AI와 대화 (화면 안에서 에이전트)
- `ui/ChatRunner.java`: 메시지마다 `claude -p <메시지> --output-format stream-json --verbose --permission-mode dontAsk --allowedTools <단계별> --disallowedTools <항상 막을 것>`을 프로젝트 폴더에서 실행하고, 이어지는 메시지는 `--resume <세션>`. 프로젝트 AGENTS.md의 `INCIDENT_DB_*`·`PROM_URL`을 환경 변수로 넘긴다
- 스트림을 읽어 진행 과정(도구 사용 한 줄, 권한 거부, 답, 비용·막은 작업)을 쌓고, 화면은 `/api/chat/poll`로 0.8초마다 받아 간다. `/api/chat/stop`으로 멈춘다
- 사용자의 `~/.claude/settings.json` 허용 규칙도 함께 적용된다 (예: `ls`가 허용돼 있으면 읽기만 단계에서도 실행됨). 막는 규칙이 허용보다 우선한다
- 실제 Claude로 확인: 질문·이어 묻기·읽기만 단계에서 수정 요청이 막히고 파일이 그대로인 것까지 (Mac)

### 빠른 실행 (화면 → 터미널 에이전트)
- `ui/AgentLauncher.java`: 이 PC에 있는 터미널 AI 도구(claude, codex, gemini -i)를 찾고, `~/.kit/run/<시각>/`에 요청 파일과 실행 스크립트를 만든 뒤 macOS는 `osascript`로 터미널, Windows는 `start powershell`로 연다. 실패하면 붙여 넣을 명령을 돌려준다
- 요청은 `"$(cat prompt.txt)"`(PowerShell은 `Get-Content -Raw`)로 한 인자로만 넘긴다. 테스트가 `$(touch …)`가 실행되지 않음을 확인한다
- Windows에서는 아직 실제로 열어 보지 않았다

### 한 사람이 여러 프로젝트
- 스킬은 공통, 프로젝트 값은 각 폴더 `AGENTS.md` (`INCIDENT_DB_TYPE`, `INCIDENT_DB_*`, `PROM_URL`). `AlertWatch.projectEnv`가 읽는다
- 사용 기록(`usage.jsonl`)에 작업 폴더(`project`)를 남긴다. `ui/Projects.java`가 AI 대화 기록의 작업 폴더 + 사용 기록으로 "내 프로젝트" 목록을 만든다 (평가·임시 폴더 제외)
- 시스템 현황(`ui/Metrics.java`)은 프로젝트별: `ui.json`의 `projects.<이름>` → 없으면 `PROM_URL` + 기본 지표. 고른 프로젝트는 `~/.kit/ui-state.json`의 `metricsProject`

### 회사·팀별 운영 (저장소 하나 = 팀 하나)
- 팀원 PC의 키트는 `~/.kit/repo`의 origin 저장소를 따라간다. 설치 때 받은 링크의 저장소가 곧 소속이다 (`install.sh`가 자기 저장소 주소를 `KIT_REPO`로 넘김)
- `get.sh`·`get.ps1`은 `KIT_REPO`로 받을 저장소를 정하고, 이미 다른 저장소가 설치돼 있으면 멈춘다 (한 PC에 키트 하나)
- 비공개 저장소는 git 인증(SSH, Git Credential Manager)으로 받는다. `INSTALL-FOR-AI.md`는 raw 주소 대신 `git clone <링크 저장소>` → `install.sh` 순서
- 역할은 GitHub 권한 + `.github/CODEOWNERS`. 피드백은 오류 아카이브(`kit archive add`, 화면의 "틀렸어요") → 팀 저장소 이슈 양식(`.github/ISSUE_TEMPLATE/ai-wrong.yml`, 사람이 확인 후 제출)
- 관리자 안내: `docs/FOR-TEAMS.md`. 한계: 복제본이라 원본 개선이 자동으로 안 들어감(두 출처 구조는 다음 단계), 팀 단위 집계 없음, 한 PC 여러 회사 미지원

## 6. 검증과 CI
```bash
python3 tools/validate_skills.py          # 스킬 형식
python3 tools/eval/test_grader.py         # 채점기·시나리오 검사 (AI 호출 없음)
python3 tools/eval/run.py --skill <이름>  # AI 실행 평가 (claude CLI 로그인 필요, 구독 사용량 사용)
cd cli && sh gradlew test                 # CLI 단위 테스트 34개
```
- **AI 실행 평가**: 시나리오의 요청을 `claude -p`로 AI에게 실제로 시키고, AI의 답변·실행 명령·만든 파일을 `case.json`의 확인 항목(있어야/없어야 할 말, 금지 명령, 파일 내용, 확인 스크립트 종료 코드)으로 기계적으로 채점한다
  - PC에 설치된 같은 이름 스킬은 시험 동안 자동으로 껐다가 다시 켠다 (안 그러면 설치본을 시험하게 됨)
  - 사용량 한도·설치본 사용 같은 시험 환경 문제는 스킬 실패가 아니라 "환경 문제"로 분리하고 `verified.json`에 남기지 않는다
- **채점기 검증**: `grader-tests/`의 실제 AI 답변(사람이 먼저 판정)을 채점기가 같은 판정으로 내리는지 확인 (5/5)
- **CI (PR마다)**: `형식 검사`, `채점기·시나리오 검사`, `CLI 테스트`가 **브랜치 보호의 필수 검사**. AI 실행 평가는 `ANTHROPIC_API_KEY` 비밀값이 있을 때만 CI에서 돌고 지금은 꺼져 있어(비용), 로컬에서 돌린다
- **로컬 검증 확인**: `run.py`가 `verified.json`에 시험한 스킬·시나리오의 지문(`tools/eval/fingerprint.py`, 파일 해시)을 남긴다. `채점기·시나리오 검사`가 AI를 부르지 않고 지금 파일의 지문과 비교해, 스킬마다 **지금 버전으로 모든 시나리오를 통과한 기록**이 없으면 실패한다. 결과 파일을 손으로 고치는 것은 막지 못하므로 PR 리뷰에서 본다
- **태그 푸시 시**: `배포 jar 검사`가 `dist/kit.jar`와 소스가 같은지 대조
- main은 PR로만 바뀐다. 저장소 관리자는 우회 가능(배포 커밋·태그를 직접 올리기 위해)

## 7. 배포 절차
1. 변경 커밋 (한글 Conventional Commits, 본문 불릿)
2. `CHANGELOG.md` 맨 위에 `## v0.x.y (날짜)` 절: 팀원이 알아야 할 것만 사람이 읽는 말로 (업데이트 때 그대로 보여 줌)
3. `tools/release.sh 0.x.y` → 버전 변경·테스트·빌드·`dist/kit.jar` 교체·검사 (커밋·태그는 안 함)
4. CHANGELOG·`cli/build.gradle`·`dist/kit.jar`를 같은 커밋으로 → `git tag v0.x.y` → main과 태그 푸시
- 버전은 `--sort=-v:refname`으로 고르므로 v0.10.0이 v0.9.0보다 최신으로 잡힌다

## 8. 꼭 알아야 할 함정 (실제로 겪은 것)
| 증상 | 원인 | 지금의 처리 |
|---|---|---|
| Windows에서 업데이트해도 옛 화면 | 실행 중인 `kit.jar`를 Windows가 잠가 교체 실패 (화면 프로그램도 자기 파일을 잠금) | 새 jar를 `kit.jar.new`로 받아 두고, 다음 실행 때 그 버전으로 대신 실행, 끝나면 교체 재시도 |
| Windows 설치가 멈춤 | 링크 생성에 관리자 권한·개발자 모드 필요 | 복사로 설치, 이후 갱신도 복사 방식 |
| Windows에서 `kit` 명령 인식 안 됨 | PATH 변경이 이미 열린 창에 반영 안 됨 | 새 창·재로그인. 시작 메뉴 바로가기로 화면 열기 |
| 화면이 새 버전을 모름 | 받아 둔 저장소만 봤음 | 화면을 열면 뒤에서 `git fetch` (5분에 한 번) |
| 평가가 엉뚱한 버전을 시험 | 설치된 같은 이름 스킬이 먼저 불림 | 시험 동안 설치본 끄기 + 환경 검사 |
| 사용 통계에 평가 세션이 섞임 | 평가도 훅을 탐 | `KIT_EVAL_FIXTURES`·작업 폴더 이름으로 제외 |
| 자동 분석이 DB를 못 봄 | 접속 설정을 명령 앞에 붙이면 허용 목록에 안 맞음, 백그라운드 PATH | 프로젝트 AGENTS.md의 `INCIDENT_DB_*`·`PROM_URL`을 읽어 환경 변수로 주입, 흔한 설치 경로 보강 |
| AI 도구가 엉뚱한 저장소를 설치하려 함 | 링크가 잘렸을 때 추측으로 다른 플러그인을 권함 | `INSTALL-FOR-AI.md`에 "추측으로 다른 저장소를 설치하지 않는다", README 맨 위 AI용 안내 |

## 9. 작업 규칙
- 스킬 frontmatter는 `name`, `description`만. SKILL.md 500줄 이하, 프로젝트별 값은 스킬에 넣지 않음
- 스크립트는 읽기 전용이 기본, 쓰기·발송은 사람 승인 절차를 스킬에 적음
- 공개 저장소다. 커밋 메시지·문서에 개인 정보·개인 경로를 넣지 않는다
- 비밀값(`.env`, 접속 정보 파일, 토큰)은 열거나 출력하지 않는다
- 자세한 규칙: `AGENTS.md`(이 저장소), `kit/context/AGENTS.md`(팀원에게 배포되는 원칙)

## 10. 지금 상태와 다음 할 일
**된 것** (2026-12-28, v0.50.2 이후)
- 설치(링크 한 문장·한 줄·Windows), 자동 업데이트(훅·화면 버튼·말로·예약 작업), CI 7개·브랜치 보호
- 스킬 17개, 시나리오 37개 (36개 통과 기록, `case4-local-repro-vs-prod`는 새로 추가해 아직 실행 기록 없음)
- 검증: 채점기 시험(과거 실제 답변), AI 채점(`judge.py`), 반복(`--repeat`)·효과 비교(`--compare`)·트리거 시험
- 팀 기능: `kit init --team`(자동 리뷰·담당 표·팀 규칙), 푸시 자동 리뷰, 작업 충돌 알림, 스크럼·팀 효과 공유(`kit share`·`kit report`), 팀 규칙(`kit rule`)
- 두 출처 구조: `kit team source <주소>`로 팀 스킬·팀 원칙 저장소를 원본 키트와 함께 받는다 (`docs/FOR-TEAMS.md` 0절)
- 오류 아카이브 → 공개 이슈 제출(`kit archive send`) → 시나리오로 반영하는 흐름, 느린 쿼리·지표 자동 감시(`kit watch`, 테스트 DB 분리)
- PostgreSQL: `db_query.sh`를 실제 postgres:16에서 확인 (읽기 전용 강제, 10초 제한, `references/postgres.md`의 조회 전부, 행 락 대기 관계)

**다음 (우선순위)**
1. 팀 프로젝트(4~5명)에서 실사용: `kit init --team`, 다른 계정 설치, 자동 리뷰·충돌 알림·스크럼이 실제로 도는지
2. 두 출처 구조 실사용: 실제 비공개 팀 저장소로 연결해 보기 (지금은 CLI 시험의 로컬 저장소로만 확인)
3. 실사용 검증: Gemini CLI, Codex(유료 계정 필요), 웹 AI
4. 공용 서버에서 `kit watch` + 팀 Slack
5. 미해결: Windows 시작 메뉴 바로가기 자동 생성이 첫 시험에서 실패 (원인 미확인, 지금은 실패 이유를 표시함)

## 11. 확인이 필요한 것 (단정하지 말 것)
- PostgreSQL에서 `watch.py`(느린 쿼리 감시)는 실제 DB로 확인하지 않았다 (`db_query.sh`만 확인함)
- Codex·Gemini의 훅 지원 여부 (지금 사용 기록은 Claude Code만)
- 회사 계정으로 사람 없이 자동 실행해도 되는지 (인증·라이선스)
- 회사 플랜에서 Gemini CLI를 쓸 수 있는지 (무료 티어는 Antigravity로 대체됐다는 공지가 있었음)
