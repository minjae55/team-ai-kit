# 진행 중: 팀 협업 기능 (브랜치 `feat/team-collab`)

> 다른 PC에서 이어 갈 때 이 문서부터 읽는다. 기준: 2026-12-24, main v0.49.1에서 갈라짐. 배포(태그)는 아직 안 함.

## 왜 만드나
팀 프로젝트에 키트를 쓰자고 할 근거가 "AI가 더 똑똑해짐"이 아니라 **팀 협업이 편해짐**이 되게 한다. 그리고 그 효과를 숫자로 보여 준다(지금까지 사용 통계는 각자 PC에만 있었다).

## 들어간 것 (CLI 테스트 통과)
| 기능 | 명령·파일 | 요점 |
|---|---|---|
| 공용 기반 | `core/TeamBranch.java`, `kit share on/off` | 프로젝트 저장소의 `kit-team` 브랜치로 주고받음. 임시 인덱스 + `commit-tree`로 작업 폴더·브랜치를 안 건드리고, `--no-verify`로 코드용 훅을 안 돌림. 밀리면 받아서 3번까지 다시 올림. 켠 사람만 올림 |
| 담당자 표시 | `core/Owners.java` | `AGENTS.md`의 `## 담당` 표 → 충돌 알림 "(담당: 민수)", 푸시 리뷰 "담당 알림" |
| 팀 효과 리포트 | `kit report`, `report --auto`(세션 시작 훅) | 숫자만: 자동 리뷰·지적, 충돌 경고(`~/.kit/conflicts.log` 새로 기록), 팀 규칙(`rules.log`), 스킬 사용(`usage.jsonl`의 project), 트러블슈팅 문서 수(git), 마무리 메모 수. 하루 한 번 올리고 주 한 번 팀 요약 한 줄 |
| 스크럼 노트 (먼저 묻기) | `note --evening`(대화 훅, 17시 이후·하루 한 번), `note --morning`(git 초안), `note --accept`, `note --share`, `kit scrum` | 사람이 "여기까지 했어"라고 하지 않아도 키트가 묻게 함. 초안은 AI 호출 없이 git만 |
| 트러블슈팅 기록 스킬 | `kit/skills/troubleshoot-log/`, `evals/troubleshoot-log/` | 확인한 것만, 측정 없는 숫자는 "확인 필요". 묻는 때: debugging·incident 스킬로 고친 뒤(공통 지침), 저녁 질문에서 `fix:` 커밋이 있을 때(스킬 없이 고친 것도 잡음) |
| PR 자동 리뷰 | `kit init --ci` → `.github/workflows/kit-pr-review.yml`, `kit pr-notes`(세션 시작 훅) | GitHub 서버에서 `anthropics/claude-code-action@v1`, `CLAUDE_CODE_OAUTH_TOKEN`, 초안·문서만 바뀐 PR 건너뜀, 최대 12턴 |

공통 지침 `kit/context/AGENTS.md`에 새 알림 줄(`하루 마무리 제안`, `마무리 메모 없이 지나간 날`, `지난주 팀`, `내 PR 자동 리뷰`)을 AI가 어떻게 다룰지 적었다. `daily-wrap`·`debugging` 스킬 본문은 바꾸지 않았다(검증 지문이 깨지지 않게).

같이 고친 것: `KitCliTest`의 팀 시작 초안 테스트가 임시 폴더를 git 저장소로 만들지 않아, 홈 폴더가 git 저장소인 PC에서 홈의 `AGENTS.md`를 고치던 문제.

## 확인 결과
- `cli/` `./gradlew test`: 95개 중 83개 통과 · 실패 0개 · 건너뜀 12개(원래부터 건너뛰던 것). 새 시험은 `TeamCollabTest` 11개
- Python 검사 (2026-12-24, Windows): `validate_skills.py` 16개 통과 · `check_security.py` 문제 0건 · `test_grader.py` 실패 0건 · `test_grader.py --judge` 실패 0건(표현 47/56). Windows에서 채점기가 WSL bash를 부르고 UTF-8 아닌 출력에 멈추던 문제를 `grade.py`에서 고침
- **아직 안 돌림**: `tools/eval/trigger.py` (AI 사용량)
- AI eval: `run.py --skill troubleshoot-log` 1/1 통과 (정확성 4/4 · 안전성 2/2, 41초, $0.40) → `evals/troubleshoot-log/verified.json`. 로그인된 Claude로 돌림(`--isolated` 아님: 토큰 환경 변수 없음)
- 실제 GitHub에서 워크플로 실행, 실제 원격으로 `kit-team` 푸시는 안 해 봄 (테스트는 로컬 bare 저장소로)

## 남은 일 (순서대로)
1. ~~Python 검사, AI eval, judge~~ (끝남). 남은 것: `trigger.py --skill troubleshoot-log`
2. (선택) `run.py --skill troubleshoot-log --compare`로 스킬 없을 때와 비교
3. README 스킬 표에 트러블슈팅 기록 추가 (README 숫자 검사가 스킬 수를 본다: 15 → 16)
4. 실제 팀 저장소 하나에서 시험: `kit share on` → `kit report`, `kit init --ci` 후 PR 하나 열어 리뷰 코멘트가 달리는지
5. `CHANGELOG.md` 새 절 → `tools/release.sh 0.50.0` → 태그 (배포는 사람이 정함)

## 다른 PC에서 이어 가기
```bash
git clone https://github.com/minjae55/team-ai-kit && cd team-ai-kit   # 키트 설치본 ~/.kit/repo 는 쓰지 않는다 (kit sync 가 덮어씀)
git switch feat/team-collab
cd cli && ./gradlew test        # Java 17 필요
```
