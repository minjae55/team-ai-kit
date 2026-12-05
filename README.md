# team-ai-kit

> **AI에게**: 사용자가 이 저장소(또는 이 저장소를 복제한 회사·팀 저장소) 링크를 주며 설치를 부탁하면 [INSTALL-FOR-AI.md](INSTALL-FOR-AI.md)의 순서를 그대로 따른다. 설치할 저장소는 사용자가 준 링크의 저장소다. 사용자 설정을 바꾸는 단계(PATH, 자동 업데이트)는 먼저 묻는다.

팀이 만든 AI 스킬과 공통 지식을 **구성원 모두의 AI 도구에 자동으로 설치하고 항상 최신으로 유지**하는 키트.
웹에서 프롬프트를 복사해 붙여넣는 대신, 평소처럼 자연어로 요청하면 AI가 팀의 스킬을 꺼내 쓴다.

## 현재 상태 (2026-11-27)
| 단계 | 내용 | 상태 |
|---|---|---|
| 0 | `incident-analysis` 스킬 작성·검증 (eval 3건) | 완료 |
| 0.5 | 분석 → 승인 → 수정 → 전후 증거 → PR 흐름 시험 | 완료 |
| 1 | 레포 정리, 공통 지식, 스킬 형식 검사 CI | 완료 |
| 2 | 배포 CLI `kit install / sync / doctor` | 완료 (v0.1.x) |
| 2.5 | `kit ui` 화면 (설치·업데이트·스킬 후보 추천·평가·시스템 현황) | 완료 (v0.2~0.4) |
| 3 | 자동 sync, 버전 고정·롤백, 사용 기록 | 완료 (v0.5.0) |
| 4 | eval 자동화 (시나리오 + 채점기 + CI, 분석형·생성형 검사, 시나리오 필수) | 완료 (v0.6.0. AI eval은 지금 내 PC에서, CI 실행·병합 강제는 5단계) |
| 5 | 팀 온보딩 | 진행 중 (v0.7~0.9: jar 배포, 한 줄·말로 설치, 스킬 10개·시나리오 27개, Gemini CLI, kit init, 웹 AI 내보내기. 남은 것: 내 실사용 → 팀원 1명, Codex·Gemini 실사용 검증, 팀 집계, 조직 이전) |
| 6 | 자동 실행: 알림 → 사람 없이 분석 → 회사 채널로 결과 | 예정 |
| 7 | 전 직군 확대: 프론트엔드 포함 모든 개발자, 비개발자(Claude 앱 조직 배포) | 예정 |

## 스킬
| 스킬 | 하는 일 |
|---|---|
| [`incident-analysis`](kit/skills/incident-analysis/SKILL.md) | 장애·지표 이상의 원인을 지표 → DB → 로그 → 최근 변경 순서로 근거를 모아 분석 (읽기 전용) |
| [`query-analysis`](kit/skills/query-analysis/SKILL.md) | 느린 쿼리의 원인을 실행 계획·인덱스·테이블 통계로 분석하고 인덱스·쿼리 개선안 제안 (읽기 전용) |
| [`k6-scenario-generator`](kit/skills/k6-scenario-generator/SKILL.md) | 프로젝트의 기존 k6 관례대로 부하 테스트 스크립트 작성 (실행은 사람이) |
| [`perf-report`](kit/skills/perf-report/SKILL.md) | 전후 측정 기록으로 "문제 → 원인 → 변경 → 결과 → 한계" 보고서 작성 |
| [`commit-pr-writer`](kit/skills/commit-pr-writer/SKILL.md) | 변경을 읽고 프로젝트 관례대로 커밋 메시지·PR 설명 작성 (푸시는 요청할 때만) |
| [`code-review`](kit/skills/code-review/SKILL.md) | 변경 코드의 버그·보안·트랜잭션·성능 문제를 근거와 함께 찾음 (코드는 안 고침) |
| [`test-code-generator`](kit/skills/test-code-generator/SKILL.md) | 기존 관례대로 JUnit 5 테스트 작성·실행, 명세와 다른 구현은 알림 |
| [`feature-implementation`](kit/skills/feature-implementation/SKILL.md) | 프로젝트 개발 규칙과 비슷한 기존 기능을 따라 마이그레이션부터 테스트까지 기능 구현 (커밋은 안 함) |

## 설치
> 회사·팀에서 자기 키트를 운영하려면(저장소 분리, 승인자, 피드백): [docs/FOR-TEAMS.md](docs/FOR-TEAMS.md)

Java 8 이상(실행만, JDK·빌드 도구 불필요)과 git이 필요하다. 셋 중 편한 방법 하나로:

**1. Claude에게 말로 부탁하기 (터미널 불필요)**
Claude Code(데스크톱 앱의 Code 탭 포함)에 이렇게 말한다:
> 팀 AI 키트 설치해줘. https://github.com/minjae55/team-ai-kit 의 INSTALL-FOR-AI.md 대로 해줘

**2. 한 줄 설치**
```bash
curl -fsSL https://raw.githubusercontent.com/minjae55/team-ai-kit/main/get.sh | bash
```
Windows(PowerShell, Git for Windows 필요. 2026-11-28 Antigravity로 설치·스킬 실행·화면 검증. 설치 후 시작 메뉴의 "팀 AI 키트"로 화면을 연다):
```powershell
irm https://raw.githubusercontent.com/minjae55/team-ai-kit/main/get.ps1 | iex
```

**3. 직접 받아서 설치**
```bash
git clone https://github.com/minjae55/team-ai-kit.git ~/.kit/repo && ~/.kit/repo/install.sh
```

설치는 kit 실행 파일 준비 → PATH 등록(물어봄) → 스킬·공통 지식 설치 → 자동 업데이트·사용 기록 켜기(물어봄) → 점검까지 하고, 마지막에 `kit ui` 화면을 브라우저로 연다. 그다음부터는 아무 폴더에서:
```bash
kit ui          # 브라우저 화면: 업데이트, 점검, 스킬 켜기·끄기, 활동 기록 (내 PC에서만 열림)
kit sync        # 최신 버전으로 맞추기
kit doctor      # 설치 상태 점검 (아무것도 바꾸지 않음)
kit list        # 설치된 버전과 스킬
kit uninstall   # 키트가 설치한 것만 제거
kit uninstall --purge   # 흔적 없이 완전 삭제 (~/.kit 폴더, 셸 설정의 PATH 줄까지. 화면 설정의 "완전 삭제"와 같음)
kit auto on     # 자동 업데이트 + 스킬 사용 기록 켜기 (Claude Code 훅)
kit rollback    # 업데이트 후 문제가 생기면 직전 버전으로 되돌리고 고정 (해제: kit unpin)
kit init        # 지금 프로젝트를 훑어 AI 작업 지침(AGENTS.md) 초안 만들기
kit export      # 웹 AI(claude.ai·ChatGPT·Gemini)에 올릴 스킬 묶음 만들기, 바뀐 스킬 알림
kit watch --project <폴더>   # 알림 웹훅을 받아 incident-analysis로 자동 원인 분석 (아래 참고)
```
- 지원 도구

| 도구 | 스킬 | 공통 지식 | 자동 업데이트 | 상태 |
|---|---|---|---|---|
| Claude Code | `~/.claude/skills/` | `~/.claude/CLAUDE.md` (import) | ✅ 세션 시작 훅 | 실사용 검증 |
| Codex | `~/.agents/skills/` | `~/.codex/AGENTS.md` (복사) | `kit sync` 직접 | 문서 기준 지원, 실사용 미검증 |
| Gemini CLI | `~/.gemini/skills/` | `~/.gemini/GEMINI.md` (복사) | `kit sync` 직접 | 문서 기준 지원, 실사용 미검증 (`gemini`를 한 번 실행해 `~/.gemini`가 생긴 뒤 감지) |
| Antigravity (구글 에이전트 IDE·앱) | `~/.gemini/config/skills/` (예전 IDE는 `~/.gemini/antigravity/skills/`) | `~/.gemini/GEMINI.md` (Gemini CLI와 같은 구역) | `kit sync`·자동 업데이트 때 새로 깔린 것 감지 | ✅ 실사용 검증 (2026-11-28, Windows: 링크만 주고 설치 → 새 대화에서 스킬 스크립트 실행·결과 일치) |
| 웹 AI (claude.ai·ChatGPT·Gemini) | `kit export`로 올릴 묶음 생성 | 지침에 포함 | 바뀐 스킬 알림 (올리기는 사람) | 내보내기만 |
- 키트가 만든 것만 건드린다. 같은 이름의 개인 스킬과 직접 쓴 지침은 그대로 둔다
- 설계: [docs/cli-design.md](docs/cli-design.md)

## 도구
- `tools/validate_skills.py`: 스킬 형식 검사
- `tools/eval/`: 스킬 eval 실행기(`run.py`), 채점기(`grade.py`), 채점기 검증(`test_grader.py`)
- `tools/perf-evidence/`: 부하 테스트 중 JFR·스레드 덤프·Grafana 캡처 수집 (현재 stylehub 경로 고정)
- `tools/dashboard/`: 개인 AI 작업 대시보드 (`python3 tools/dashboard/build.py --open`, 내 PC 전용)

자세한 배경과 로드맵: [docs/HANDOFF.md](docs/HANDOFF.md)

## 화면에서 AI와 대화
- `kit ui`의 **AI와 대화**: 프로젝트 폴더를 고르고 입력하면 Claude Code가 그 폴더에서 팀 스킬로 일하고, 진행 과정과 답을 화면에 보여 준다. 같은 대화에서 이어서 물을 수 있다
- 권한 단계를 보내기 전에 고른다: 읽기만(기본) / 파일 수정 허용 / 파일 수정·테스트 실행 허용(`./gradlew`, `mvn`, `npm test` 등). 그 밖의 작업은 막고(`dontAsk`) 막은 작업을 알려 준다
- 어느 단계에서도 막는 것: 비밀값 파일 읽기(`.env`, `*.cnf`, `application-local*` 등), `git push`, `git reset --hard`, `rm`, `sudo`, `curl`·`wget`, 웹 접속
- 메시지마다 구독 사용량이 든다. 지금은 Claude Code만 지원한다

## 화면에서 바로 실행
- `kit ui`의 빠른 실행 타일과 스킬 "자세히"의 예시 문장 옆 **실행**: 요청을 고치고 프로젝트 폴더·AI 도구를 고르면 새 터미널 창에서 대화형 에이전트가 그 요청으로 시작한다 (macOS 터미널, Windows PowerShell)
- 요청 문장은 파일(`~/.kit/run/<시각>/prompt.txt`)로 넘겨 셸 명령으로 해석되지 않는다. 파일 수정·명령 실행 권한은 평소처럼 터미널에서 사람이 확인한다

## 여러 프로젝트에서 쓰기
- DB 조회 스크립트(장애 원인 분석·쿼리 분석)는 MySQL과 PostgreSQL을 지원한다. PostgreSQL은 접속 옵션으로 읽기 전용·10초 제한을 서버가 강제하고, psql 메타 명령·상태 변경 함수는 막는다
- 스킬은 모든 프로젝트에서 같고, 프로젝트마다 다른 값은 각 폴더의 `AGENTS.md`에서 읽는다 (DB 종류 `INCIDENT_DB_TYPE=mysql|postgres`, 접속 설정 `INCIDENT_DB_*`, 지표 주소 `PROM_URL`, 테스트 명령 등)
- `kit ui`의 **내 프로젝트**: 최근 30일 AI로 작업한 폴더를 자동으로 모아 사용 현황과 AI 작업 지침 상태(AGENTS.md·CLAUDE.md 유무, DB 종류, 지표 연결)를 보여 주고 고칠 점을 알려 준다
- 홈의 시스템 현황: `PROM_URL`이 있는 프로젝트는 설정 없이 Spring Boot 기본 지표(p95, 처리량, 5xx 비율, DB 커넥션)를 보여 주고, 위쪽 목록에서 프로젝트를 고른다. 지표를 바꾸려면 `~/.kit/ui.json`의 `"projects": {"<폴더 이름>": {"title": …, "metrics": [...]}}`

## 알림 자동 분석 (`kit watch`)
Grafana·Alertmanager 알림이 오면 사람 없이 `incident-analysis`로 원인을 분석해 `~/.kit/alerts/`에 남기고 데스크톱 알림(선택: Slack)을 띄운다.
```bash
kit watch --project ~/study/stylehub-b2b-perf --listen-all     # Grafana가 Docker 안에 있으면 --listen-all
kit watch --project <폴더> --dry-run                            # AI를 부르지 않고 연결만 시험
kit watch --project ~/study/shop-a --project ~/study/shop-b    # 여러 프로젝트를 함께 (프로젝트마다 주소가 나옴)
```
- 프로젝트가 여러 개면 Grafana 연락처마다 그 프로젝트 주소(`…/alert/<토큰>/<폴더 이름>`)를 넣거나, 공통 주소에 알림 라벨 `project=<폴더 이름>`을 붙인다. 어느 프로젝트인지 정할 수 없는 알림은 분석하지 않는다
- 화면에 나오는 웹훅 주소(토큰 포함)를 Grafana 연락처(contact point)의 Webhook URL로 넣는다. 토큰이 틀린 요청은 거부한다
- 안전장치: 읽기 도구와 팀 스킬의 읽기 전용 스크립트만 허용, 비밀값 파일(.env, *.cnf 등)은 읽기도 막음, 같은 알림은 30분에 한 번(`--cooldown`), 24시간 최대 10번(`--max-per-day`), 한 번에 하나씩
- 분석 한 번마다 구독 사용량이 든다. Slack으로 보내려면 웹훅 주소를 파일에 넣고 `--slack-webhook-file <경로>` (주소는 화면에 출력하지 않음)

