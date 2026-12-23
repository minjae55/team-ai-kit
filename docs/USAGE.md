# 자세한 사용법

처음이라면 [README](../README.md)만 봐도 충분해요. 여기는 명령과 고급 기능을 모아 둔 곳이에요.

## 지원하는 AI 도구

| 도구 | 자동 업데이트 | 확인 상태 |
|---|---|---|
| Claude Code (데스크톱 앱 Code 탭 포함) | ✅ 6시간마다 + 열 때 (바뀐 내용을 AI가 알려 줌) | 실사용 확인 |
| Antigravity (구글 에이전트 IDE·앱) | ✅ 6시간마다 | 실사용 확인 (Windows) |
| Codex | ✅ 6시간마다 | 문서 기준 지원 |
| Gemini CLI | ✅ 6시간마다 | 문서 기준 지원 (`gemini`를 한 번 실행한 뒤 감지) |
| 웹 AI (claude.ai · ChatGPT · Gemini) | `kit export`로 올릴 묶음을 만들고, 올리기는 직접 | 내보내기만 |

키트는 자기가 만든 것만 건드려요. 같은 이름의 개인 스킬과 직접 쓴 지침은 그대로 둬요.

## 명령 모음

```bash
kit ui                  # 브라우저 화면 (지금은 잠시 쉬는 중: 안내만 하고 끝남)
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
kit archive scenario    # (관리자) 틀린 기록을 eval 시나리오 초안으로 (키트 저장소 복제본 폴더에서)
kit candidates          # 팀 스킬 없이 반복한 일 찾기
kit propose             # 스킬 제안 이슈 올리기
kit auto on             # 자동 업데이트(6시간마다, 운영체제 예약 작업) + 사용 기록(Claude Code 훅) 켜기
kit rollback            # 업데이트 후 문제가 생기면 직전 버전으로 (해제: kit unpin)
kit init                # 지금 프로젝트의 AI 작업 지침(AGENTS.md) 초안 만들기
kit init --team         # 팀 프로젝트 시작용: 푸시 자동 리뷰, 기능 폴더별 담당 표, 실행법, 팀 규칙, 커밋 규칙까지 (첫 회의에서 (이름)과 규칙을 채워 PR로)
kit export              # 웹 AI에 올릴 스킬 묶음 만들기
kit watch --project <폴더>   # 알림을 받아 자동으로 원인 분석 (아래 참고). 느린 쿼리 자동 감시는 세션을 열 때 저절로 켜짐
kit uninstall           # 키트가 설치한 것만 제거
kit uninstall --purge   # 흔적 없이 완전 삭제: 스킬·지침·Claude 훅, 저장소마다 넣은 푸시 리뷰 훅, 켜진 자동 감시, ~/.kit 폴더, 셸 설정의 PATH 줄까지. AI에게 "키트 완전히 지워줘"라고 해도 돼요
```
gh(GitHub CLI)에 로그인돼 있으면 제출·제안·가입 요청이 바로 이슈로 올라가요. 아니면 내용이 채워진 이슈 링크를 줘요.

## 더 쓰기

### 화면에서 AI와 대화 · 바로 실행

- `kit ui`의 **AI와 대화**: 프로젝트 폴더를 고르고 입력하면 Claude Code가 그 폴더에서 팀 스킬로 일하고, 진행 과정과 답을 화면에 보여 줘요
  - 권한 단계는 보내기 전에 골라요: 읽기만(기본) / 파일 수정 허용 / 파일 수정·테스트 실행 허용
  - 어느 단계에서도 막는 것: 비밀값 파일 읽기(`.env`, `*.cnf`, `application-local*` 등), `git push`, `git reset --hard`, `rm`, `sudo`, `curl`·`wget`, 웹 접속
- 빠른 실행 타일과 스킬 예시 문장 옆 **실행**: 새 터미널 창에서 대화형 에이전트가 그 요청으로 시작해요 (macOS 터미널, Windows PowerShell)

### 여러 프로젝트에서 쓰기

- DB 조회 스크립트(장애 원인 분석·쿼리 분석)는 MySQL과 PostgreSQL을 지원해요. PostgreSQL은 읽기 전용·10초 제한을 서버가 강제해요
- 프로젝트마다 다른 값은 각 폴더의 `AGENTS.md`에 적어요 (`INCIDENT_DB_TYPE=mysql|postgres`, `INCIDENT_DB_*`, `PROM_URL`, 테스트 명령 등)
- `kit ui`의 **내 프로젝트**: 최근 30일 AI로 작업한 폴더를 모아 사용 현황과 작업 지침 상태를 보여 주고 고칠 점을 알려 줘요
- 홈의 시스템 현황: `PROM_URL`이 있는 프로젝트는 Spring Boot 기본 지표(p95, 처리량, 5xx 비율, DB 커넥션)를 보여 줘요. 바꾸려면 `~/.kit/ui.json`의 `"projects"`

### 푸시할 때 자동 코드 리뷰 (kit review)
팀 저장소의 `AGENTS.md`에 `KIT_REVIEW=push` 한 줄을 넣으면, 키트를 쓰는 팀원이 그 저장소에서 Claude 세션을 열 때 `pre-push` 훅이 들어갑니다. 그 뒤로는 `git push`만 하면 됩니다.
- 푸시는 막지 않아요. 리뷰는 뒤에서 돌고(보통 10~30초), 맥 알림이 오고, 문제가 있으면 다음 Claude 대화 맨 앞에 알려요. 전체 결과는 `~/.kit/reviews/`에 남아요
- 팀 규칙(`AGENTS.md`)을 어긴 곳은 규칙 줄(`AGENTS.md:4`)과 코드 줄을 함께 짚어요. 버그·보안·트랜잭션·성능은 `code-review` 스킬 기준으로 봐요
- 토큰 절약: diff와 팀 규칙을 한 번에 넣고, 사용자 설정·MCP·전역 지침은 싣지 않고, 문서·잠금 파일만 바뀐 푸시는 AI를 부르지 않아요. 모델은 Sonnet(`--model`로 변경)
  - 실측(16줄 변경, 문제 4건): 바꾸기 전 10턴·$0.26·32초 → 4턴·$0.027·13초, 같은 문제 4건을 찾음
- 제한: 하루 20번, 같은 커밋은 한 번, 3000줄이 넘으면 건너뜀. 다른 pre-push 훅이나 husky(`core.hooksPath`)가 있으면 건드리지 않고 넣을 줄을 알려 줘요
- 직접: `kit review`(지금 브랜치를 기본 브랜치와 비교), `kit review --install`(이 저장소만 켜기), `kit review --uninstall`(끄기, 세션을 열어도 다시 안 켬)

### 팀 학습 루프: AI 교정 → 팀 규칙 (kit rule)
한 팀원이 AI의 실수를 바로잡으면, 그 교정을 팀 규칙으로 만들어 모두의 AI와 자동 리뷰가 지키게 합니다.
1. 대화하던 AI가 교정("아니, 예외는 던져야지")을 알아채고 오류 초안과 함께 `팀 규칙 후보: … · 이유: …`를 보여 줘요. 이번 한 번의 요구나 취향이면 후보를 만들지 않아요
2. 사람이 "응"이라고 하면 `kit rule --add "…" --why "…"`가 프로젝트 `AGENTS.md`의 규칙 절 끝에 한 줄을 넣어요(같은 규칙은 다시 안 넣음). 커밋은 하지 않아요
3. PR로 올려 팀원이 함께 보고 병합해요
4. 이후 팀원 AI가 그 규칙을 읽고, 어기면 푸시 자동 리뷰가 그 줄(`AGENTS.md:6`)을 근거로 알려요
- 실측: 규칙을 넣은 뒤 그 규칙을 어긴 커밋을 리뷰 → 2턴·$0.020·9초에 `AGENTS.md:6` 위반으로 잡음
- 사람이 승인하지 않으면 규칙 파일을 고치지 않아요

### 느린 쿼리 자동 감시 (설정 없이)

프로젝트 `AGENTS.md`에 DB·지표 설정(`INCIDENT_DB_*`, `PROM_URL`)이 있으면, 그 프로젝트에서 Claude Code 세션을 열 때 감시가 뒤에서 켜져요.
- 15초마다 DB 쿼리 통계(MySQL performance_schema, PostgreSQL pg_stat_statements)와 Prometheus를 봐요. 평균 200ms 이상인 쿼리가 생기면 바로 "감지" 알림을 띄워요
- 이어서 장애 원인 분석 스킬로 원인을 분석하고, 3줄 요약을 데스크톱 알림으로 보내요. 전체 분석은 `~/.kit/alerts/`에 남아요
- 같은 쿼리는 30분에 한 번, 분석은 하루 최대 10번만 해요(구독 사용량). DB는 읽기만 하고, 조치는 제안만 해요
- 12시간 뒤나 DB가 계속 응답하지 않으면 스스로 꺼지고, 다음 세션을 열 때 다시 켜져요
- 자원(실제 MySQL로 1분 측정): 메모리 약 75MB(Java 약 61MB + 감시 스크립트 약 12MB), CPU는 15초에 0.02초 안팎. DB 조회용 `docker exec`가 쓰는 CPU는 따로 재지 않음
- 실제로 확인한 예: 함수로 감싼 전체 스캔 쿼리(한 번에 약 0.5초)를 5번 실행 → 3초 안에 감지 알림 → 86초 뒤 분석 알림 ("앱이 아니라 수동 접속 세션이 낸 쿼리, `DATE(created_at)` 때문에 인덱스 범위 검색 불가, 범위 조건과 인덱스 제안")
```bash
kit watch --stop                                 # 켜진 자동 감시 끄기
touch ~/.kit/watch-off                           # 다시는 자동으로 켜지 않기 (지우면 다시 켜짐)
kit watch --poll --no-webhook --project <폴더> --slow-ms 100 --interval 30   # 직접 켜기 (기준·간격 바꾸기)
```
- 감시 기록: `~/.kit/watch/<프로젝트>.log`, 감시 스크립트 기록: `~/.kit/watch/<프로젝트>/alerts.md`

- 알림 모양: AI는 항목(등급·제목·상황·원인·영향·할 일·수치·위치·확인 못 함)만 짧은 해요체로 채우고, 키트가 Slack·맥 알림 모양을 일정하게 그려요
  ```
  ℹ️ 조치 불필요 · 결제 중 짧은 잠금 대기 7건  18:51 · stylehub-b2b-perf
  • 상황  결제 확인 중 주문 잠금 대기가 7건 있었어요.
  • 원인  같은 주문을 동시에 결제해서 순서대로 기다린 것으로 보여요.
  • 영향  없음
  • 할 일  모니터링 서버를 다시 켤지 정해 주세요. 승인 필요
  📊 대기 평균 27ms · 최대 94ms · 지금 대기 0건
  ```
- 자세히 보기: 알림은 요약이에요. 근거 표·원인 후보·되돌리는 방법까지 담긴 전체 분석은 `~/.kit/alerts/`에 남고, 다음 Claude 대화 맨 앞에도 한 줄로 알려요. 그 대화에서 "방금 알림 자세히"라고 하면 AI가 전체 분석을 읽고 설명하며, 필요하면 읽기 전용으로 이어서 분석해요. DB 변경·재시작은 사람이 승인해야 해요
### 알림 자동 분석 (kit watch)

Grafana·Alertmanager 알림이 오면 사람 없이 장애 원인 분석 스킬로 원인을 분석해 `~/.kit/alerts/`에 남기고 데스크톱 알림(선택: Slack)을 띄워요.
```bash
kit watch --project ~/work/shop --listen-all     # Grafana가 Docker 안에 있으면 --listen-all
kit watch --project <폴더> --dry-run              # AI를 부르지 않고 연결만 시험
kit watch --project ~/work/shop-a --project ~/work/shop-b   # 여러 프로젝트 (프로젝트마다 주소가 나옴)
```
- 화면에 나오는 웹훅 주소(토큰 포함)를 Grafana 연락처(contact point)의 Webhook URL로 넣어요. 토큰이 틀린 요청은 거부해요
- 안전장치: 읽기 도구와 팀 스킬의 읽기 전용 스크립트만 허용, 비밀값 파일은 읽기도 막음, 같은 알림은 30분에 한 번(`--cooldown`), 하루 최대 10번(`--max-per-day`)
- 분석 한 번마다 구독 사용량이 들어요. Slack은 웹훅 주소를 파일에 넣고 `--slack-webhook-file <경로>`

