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
kit team source <주소>  # 팀 스킬·팀 원칙 저장소를 두 번째 출처로 연결 (--off 로 끊기, 주소 없이 실행하면 지금 연결)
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
kit init --ci           # PR 자동 리뷰 GitHub Actions 워크플로 만들기 (.github/workflows/kit-pr-review.yml)
kit share on|off        # 이 프로젝트의 팀 공유 켜기·끄기: 주간 숫자(stats)와 스크럼 한 줄(scrum)을 kit-team 브랜치로
kit report              # 팀 효과 리포트: 팀원별 자동 리뷰·충돌 경고·팀 규칙·스킬 사용·트러블슈팅 기록 (미리보기: kit report --share --dry-run)
kit scrum               # 팀 스크럼: 팀원들이 올린 한 일·오늘 할 일·막힌 것
kit note --share        # 내 하루 마무리 메모를 팀 스크럼에 올리기 (--plan "오늘 할 일")
kit pr-notes            # 내 열린 PR에 달린 자동 리뷰 코멘트 (gh 필요)
kit mode light|full     # 지침 모드. light(기본): 🍀 머리말·3줄 요약·기록 제안 없이 평소처럼 / full: 키트 부가 기능 모두. AI에게 "키트 가볍게 해줘"
kit notices             # 세션을 열 때 모은 키트 알림 전부 (평소엔 가장 중요한 하나만 떠요. AI에게 "키트 알림 보여줘")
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

### 하루 마무리와 다음 날 아침 (daily-wrap)
- "오늘 마무리해줘"라고 하면 AI가 git 기록(오늘 커밋, 커밋 안 한 변경, 새로 생긴 TODO, 푸시 안 한 커밋)을 읽어 오늘 한 일 · 남은 일 · 내일 시작점(`파일:줄`)을 정리하고 스크럼용 한 줄도 줘요. 코드·커밋은 건드리지 않아요
- 내일 할 일은 짐작하지 않고 이 순서로 골라요: 하다 만 변경 → 오늘 생긴 TODO → 대화에서 남긴 일 → 푸시·PR 안 한 것. 근거가 약하면 `(추정)`이라고 붙여요
- 메모는 `~/.kit/notes/<프로젝트>/<날짜>.md`(이 PC에만)에 저장되고, 다음 날 그 프로젝트에서 세션을 열면 "내일 시작점"이 한 번 맨 앞에 떠요
- **먼저 묻기**: 사람이 "여기까지 했어"라고 말하지 않아도 돼요
  - 저녁(기본 17시, 환경 변수 `KIT_WRAP_AT`으로 바꿈) 대화 때, 오늘 이 저장소에 내 커밋이 있는데 메모가 없으면 AI가 답변 끝에 "마무리 메모 남길까요?"를 하루 한 번 물어요. `fix:` 커밋이 있으면 트러블슈팅 기록도 같이 물어요
  - 대답 없이 지나가면, 다음 날 세션을 열 때 키트가 git만으로(AI 호출 없음) 초안을 만들어 "이대로 남길까요? 오늘은 이것부터 할까요?"를 물어요. 확정: `kit note --accept <날짜>`
  - 팀 스크럼 공유(`kit share on`)를 켰으면 "팀 스크럼에 올릴까요?"까지 물어요. 팀 전체는 `kit scrum`
- 먼저 묻기는 Claude Code 훅으로 돌아요. Codex·Gemini에서는 "오늘 마무리해줘"라고 말해야 해요

### 팀 공유와 팀 효과 리포트 (kit share, kit report, kit scrum)
- 서버 없이 프로젝트 저장소의 `kit-team` 브랜치로 주고받아요. 키트가 git 내부 명령으로 올려서 **내 작업 폴더·브랜치·스테이징은 건드리지 않고**, 코드용 pre-push 훅(자동 리뷰·린트)도 돌리지 않아요
- 켠 사람만 올라가요: `kit share on`(프로젝트마다, 이 PC의 `~/.kit/share.json`). 올라가는 건 **숫자와 스크럼 한 줄뿐**이에요. 요청 원문·코드·규칙 문장·파일 경로는 안 올라가요. 미리보기: `kit report --share --dry-run`
- 켜 두면 세션을 열 때 하루 한 번 이번 주 숫자를 올리고, 일주일에 한 번 "지난주 팀 N명: 자동 리뷰 12번(지적 9건), 충돌 경고 3번 …" 한 줄을 알려 줘요
- `kit report`: 팀원별 표(자동 리뷰·리뷰 지적·충돌 경고·팀 규칙·스킬 사용·트러블슈팅·마무리 메모), 이번 주와 지난주
- 끄기: `kit share off` (이미 올라간 기록은 브랜치에 남아요)

### 담당자 표시
- `kit init --team`이 만든 `AGENTS.md`의 "## 담당" 표에 이름을 채우면, 작업 충돌 알림에 "(담당: 민수)"가 붙고, 푸시 자동 리뷰는 남의 담당 파일을 고쳤을 때 "담당 알림: `OrderService.java`(민수)"를 덧붙여요. `(이름)`처럼 안 채운 칸은 담당자 없음으로 봐요

### PR 자동 리뷰 (GitHub Actions)
- `kit init --ci`가 `.github/workflows/kit-pr-review.yml`을 만들어요. PR이 열리거나 Ready for review가 되면 **GitHub 서버에서** 팀 규칙(`AGENTS.md`)과 팀 code-review 스킬로 리뷰해서, PR의 줄 단위 코멘트와 요약 코멘트로 남겨요. 아무도 부탁하지 않아도 돼요
- 준비: `claude setup-token`으로 토큰을 만들어 저장소 Secrets에 `CLAUDE_CODE_OAUTH_TOKEN`으로 넣고, 이 파일을 기본 브랜치에 올려요
- 사용량: 토큰을 만든 사람의 Claude 구독으로 **모든 팀원 PR**이 리뷰돼요. 초안 PR·문서만 바뀐 PR은 건너뛰고, 한 번에 최대 12턴이에요. 커밋을 더 올릴 때마다 다시 리뷰하려면 `types`에 `synchronize`를 더해요(사용량이 그만큼 늘어요). 팀 공용이면 Console API 키(`ANTHROPIC_API_KEY`)를 권장해요
- 결과는 PR 화면에서 봐요. 다음 Claude 세션을 열면 내 PR에 새로 달린 자동 리뷰를 한 줄로도 알려 줘요(`kit pr-notes`, gh 로그인 필요)

### 트러블슈팅 기록 (troubleshoot-log)
- 고친 버그·장애를 `docs/troubleshooting/<날짜>-<제목>.md`에 문제 → 원인 → 해결 → 근거 → 배운 점으로 남겨요. 커밋·코드·테스트에서 확인한 것만 쓰고, 측정 기록이 없는 숫자는 "확인 필요"로 둬요. 커밋은 사람이 해요
- 이럴 때 AI가 먼저 물어요: debugging·incident-analysis 스킬로 원인을 확인하고 고쳤을 때, 그리고 저녁 마무리 질문에서 오늘 `fix:` 커밋이 있을 때(스킬을 안 쓰고 고쳤거나 다른 AI 도구로 고친 것도 잡혀요)

### 작업 충돌 감지 (kit conflicts)
- 세션을 열 때 키트가 `git fetch`로 팀원의 원격 브랜치를 보고, 내가 바꾸는 파일(이 브랜치 커밋 + 커밋 안 한 변경)을 최근 14일 안에 팀원도 다른 브랜치에서 바꿨으면 알려요: "`OrderService.java` 민수(feat/payment, 2시간 전)도 수정 중"
- 서버 없이 git만 써요. 팀원이 작업 브랜치를 자주 푸시할수록 정확해요(초안 PR도 좋아요). fetch는 10분에 한 번만 해요
- 푸시할 때도 확인해요(푸시 자동 리뷰가 켜진 저장소): 푸시하는 커밋이 바꾼 파일을 팀원도 고치고 있으면 터미널에 바로 "작업 충돌 주의(푸시): `OrderService.java` 민재(feat/order-pay)도 수정 중"이 뜨고, 다음 AI 대화에도 한 번 알려요. 푸시는 막지 않아요
- 직접: `kit conflicts`, 또는 AI에게 "충돌 날 만한 작업 있어?"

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
- 테이블 생성·변경·삭제(`CREATE`·`ALTER`·`DROP` 등)는 느린 쿼리로 보지 않아요
- 같은 DB 서버의 다른 DB(예: 테스트용 `stylehub_test`)에서 생긴 느린 쿼리·락 대기는 `INCIDENT_DB_NAME`(감시 대상)과 나눠서 `ℹ [테스트 DB stylehub_test] 행 락 대기 19건`으로 기록만 해요. AI 분석·Slack 없이 다음 대화에 한 줄로 알려요. 아예 안 보려면 프로젝트 `AGENTS.md`에 `export WATCH_TEST_DB=off`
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

