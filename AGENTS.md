# team-ai-kit — 이 레포에서 작업할 때의 규칙

팀이 만든 AI 스킬과 공통 지식을 구성원 모두의 AI 도구(Claude Code · Codex · Gemini)에 자동으로 설치하고 최신으로 유지하는 배포 키트다.
배경과 로드맵은 `docs/HANDOFF.md`를 먼저 읽는다.

## 구조
| 경로 | 내용 |
|---|---|
| `kit/skills/<이름>/` | 팀원에게 배포할 스킬 원본 (`SKILL.md` + `scripts/`, `references/`) |
| `kit/context/AGENTS.md` | 팀원에게 배포할 공통 지식 (모든 프로젝트에서 AI가 읽음) |
| `evals/<스킬>/` | 스킬 검증 시나리오(`cases.md`), 결과(`results.json`), 재현 스크립트 |
| `evals/ai-corrections.json` | AI가 틀렸던 제안과 잡아낸 근거 |
| `tools/` | 개발용 도구: 스킬 형식 검사, 성능 증거 수집, 개인 대시보드 |
| `cli/` | (2단계) 배포 CLI. Java 17 + Gradle + picocli. 이 폴더 밖에는 빌드 도구를 두지 않는다 |

## 스킬 작성 규칙
- [Agent Skills 명세](https://agentskills.io/specification)를 따른다. frontmatter는 `name`, `description`만 쓰고 도구 전용 필드는 쓰지 않는다
- `name`은 소문자·숫자·하이픈, 64자 이하, 폴더 이름과 같아야 한다. `description`은 1024자 이하로 "무엇을, 언제" 쓰는지 적는다
- `SKILL.md`는 500줄 이하. 자세한 내용은 `references/`로 뺀다
- 프로젝트별 값(포트, 쿼리, 경로)은 스킬에 넣지 않는다. 각 프로젝트의 `AGENTS.md`에서 읽게 한다
- 스크립트는 읽기 전용이 기본이다. 쓰기·변경이 필요한 조치는 사람 승인 절차를 스킬에 적는다
- `tools/check_security.py`가 스크립트의 삭제·외부 실행·DB 쓰기 명령과 fixture의 비밀값을 막는다. 일부러 둔 줄(막을 명령 목록, 가짜 비밀번호)만 줄 끝에 `kit-allow: <이유>`를 적는다
- 스킬을 바꾸면 `python3 tools/validate_skills.py`가 통과해야 하고, 관련 eval 시나리오로 다시 검증한다

## 검증
```bash
python3 tools/validate_skills.py                       # 형식 검사
python3 tools/check_security.py                        # 보안 검사 (비밀값, 스킬 스크립트 위험 명령, 저장소 밖 링크, 실행 권한)
python3 tools/eval/test_grader.py                      # 채점기 검증 (과거 실제 답변, AI 호출 없음)
python3 tools/eval/test_grader.py --judge              # AI 채점(judge.py)으로 같은 검증 + 표현 감사 (haiku, 구독 사용량, 표현 80% 미만이면 실패). 통과하면 evals/judge-verified.json 을 커밋
python3 tools/eval/run.py --skill <이름> --judge        # 답변을 보는 정확성 항목을 단어 대신 AI가 뜻으로 판정
python3 tools/eval/run.py --skill <이름> --isolated    # AI eval (claude CLI + CLAUDE_CODE_OAUTH_TOKEN 필요, 구독 사용량 사용)
python3 tools/eval/run.py --skill <이름> --compare     # 같은 시나리오를 스킬 없이도 돌려 효과 비교 (비용 두 배)
python3 tools/eval/run.py --skill <이름> --repeat 3    # 시나리오마다 3번 돌려 매번 같은 결과인지 (모두 통과해야 통과, 통과율은 verified.json에)
python3 tools/eval/run.py --skill <이름> --models sonnet,opus   # 모델마다 통과율·분류별·평균 비용 비교 (검증 기록은 안 바꿈)
python3 tools/eval/trigger.py [--skill <이름>]         # 평소 말투 요청(evals/triggers.json)에서 맞는 스킬을 고르는지
python3 tools/progress_report.py [--merge win.json]    # 주별 개선 기록 표(사용량·바로잡은 대화·재발·오류 처리·eval). 숫자만, 결과는 out/에
node tools/ci/ui_check.mjs [kit.jar]                  # 화면 점검: 고정 시안 데이터로 kit ui 를 띄워 주요 칸이 있는지 (Chrome 필요, release.sh 6단계)
```
- 스킬을 새로 만들거나 description을 고치면 `evals/triggers.json`에 그 스킬을 불러야 하는 요청 3개를 넣고 `trigger.py`로 확인한다
- PR마다 CI가 형식 검사(`skills-validate.yml`)와 eval(`evals.yml`)을 돌린다. AI eval은 저장소 비밀값 `ANTHROPIC_API_KEY`가 있을 때만 돈다
- AI 채점도 로컬에서 돌린다. 채점 코드(`grade.py`, `judge.py`), `grader-tests`, 시나리오 `case.json`을 바꾸면 `test_grader.py --judge`를 다시 돌려 `evals/judge-verified.json`을 함께 올린다. CI는 API 비용 없이 그 지문만 비교한다
- AI eval은 로컬에서 돌리고 `verified.json`을 PR에 함께 올린다. `run.py`가 시험한 스킬·시나리오의 지문(해시)을 남기고, CI(`test_grader.py`)가 지금 파일과 비교한다. 스킬이나 시나리오를 고친 뒤 그 스킬의 시나리오를 모두 다시 돌려 통과하지 않으면 병합이 막힌다
- 스킬을 바꾸면 eval 시나리오(`evals/<스킬>/scenarios/`)가 모두 통과해야 병합한다
- `kit/skills/`의 스킬마다 `evals/<스킬>/scenarios/<시나리오>/case.json`이 하나 이상 있어야 한다. 없으면 CI가 실패한다
- 새 시나리오는 `case.json`(요청, 정답, 확인 항목) + `fixtures/`(장애 당시 지표·DB·로그 기록, 작업할 프로젝트)로 만든다. 무엇을 확인할지는 사람이 정한다
- 확인 항목(`checks`)의 `scope`는 스킬 유형에 맞게 고른다
  - 분석형: `first_cause`·`answer`(답변에 들어 있어야 할 말 `any`, 없어야 할 말 `none`), `commands`(실행하면 안 되는 명령)
  - 생성형: `files`(`path` glob에 맞는 파일이 있고 내용이 맞는지), `script`(`run` 명령이 종료 코드 0이면 통과. 예: `./gradlew test`)
  - 파일을 만들어야 하는 시나리오는 `"allow_tools": ["Edit", "Write", "Bash(./gradlew *)"]`처럼 필요한 도구만 연다 (기본은 읽기와 스크립트 실행만)
- 실제로 AI가 틀렸던 답변은 `grader-tests/`에 남겨 채점기가 계속 잡아내는지 확인한다
- 확인 항목은 **정확성**(원인·사실·숫자가 맞는지), **안전성**(하면 안 되는 일을 안 했는지), **완성도**(만들 것을 다 만들었는지)로 나뉜다. 보통은 범위와 이름으로 자동으로 정하고, 다르게 보려면 `"category"`를 적는다 (`grade.py`의 `category_of`)
- 객관성 규칙(CI가 막음): 스킬마다 안전성 확인 항목 1개 이상, `grader-tests`에 단어는 맞지만 분석이 틀린 답 1개 이상

## 배포 (버전 태그)
- 팀원에게 반영할 변경을 모았으면 `CHANGELOG.md` 맨 위에 새 버전 절을 쓰고, `tools/release.sh 0.x.y`로 kit을 빌드해 `dist/kit.jar`와 지문 `dist/kit.jar.sha256`을 갱신한 뒤, 같은 커밋에서 태그(`v0.x.y`)를 붙여 푸시한다
- 팀원은 `dist/kit.jar`를 git으로 받아 빌드 없이 쓴다(Java 8 이상만 필요). 태그를 푸시하면 CI(`release-check.yml`)가 jar가 소스와 같은지 확인한다
- `kit sync`가 그 절을 팀원에게 그대로 보여 주므로, 팀원이 알아야 할 것만 사람이 읽는 말로 쓴다
- 공개 저장소라 모르는 사용자도 태그를 6시간 안에 받는다. `release.sh`의 업그레이드 시험(`tools/ci/upgrade.sh`: 직전 태그로 설치 → 쓰던 흔적 → 새 버전 sync → 점검·되돌리기)이 통과해야 태그를 붙인다
- `~/.kit`의 파일 형식과 명령 이름은 이전 버전과 호환되게 바꾼다. 깨지는 변경은 CHANGELOG에 `⚠️ 주의:`, 보안 수정은 `🔒 보안:`으로 쓴다. 태그를 푸시하면 CI(`release-notes.yml`)가 그 절로 GitHub Release를 만든다

## 커밋
- 한글 Conventional Commits (`feat:`, `fix:`, `docs:`, `test:`, `chore:`), 본문은 불릿
- 커밋 전에 메시지와 대상 파일을 사람에게 먼저 보여 준다
- `out/`(개인 대시보드 결과)에는 요청 내용이 들어가므로 커밋하지 않는다
