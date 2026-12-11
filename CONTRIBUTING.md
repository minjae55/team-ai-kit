# 스킬 추가·수정 안내

팀 키트에는 **팀원 누구나 쓸 만하고, 시나리오로 검증된 스킬**만 들어간다. main은 PR로만 바뀌고, 검사를 통과해야 병합된다.

## 1. 스킬이 될 만한가
- 두 명 이상이 반복하는 작업인가 (`kit ui`의 "스킬로 만들면 좋을 반복 작업"이 근거가 된다)
- 프로젝트가 달라도 같은 절차로 할 수 있는가 (프로젝트별 값은 각 프로젝트 `AGENTS.md`로)
- 한 사람만 쓰는 업무라면 팀 키트가 아니라 개인 스킬(`~/.claude/skills/`)로 둔다

## 2. 만들기
```
kit/skills/<이름>/
  SKILL.md        # frontmatter는 name, description만. 500줄 이하
  scripts/        # 판정·계산은 스크립트로 (AI가 눈으로 판정하지 않게). 읽기 전용이 기본
  references/     # 긴 설명, 양식, 체크리스트
```
- `description`에 "무엇을, 언제" 쓰는지와 실제 요청 예시("…해줘")를 넣는다. AI가 이걸 보고 스킬을 고른다
- 쓰기·변경·발송처럼 되돌리기 어려운 동작은 사람 승인 절차를 적는다
- 스크립트에 삭제(`rm -rf`), 내려받아 실행(`curl | sh`), DB 쓰기(`DELETE`, `DROP`), `sudo`, `git push` 같은 명령이 있으면 `보안 검사`가 PR을 막는다. 막을 명령 목록처럼 일부러 둔 줄만 줄 끝에 `kit-allow: <이유>`를 적는다 (`python3 tools/check_security.py`)
- fixture에는 실제 토큰·키·비밀번호를 넣지 않는다. 같은 검사가 토큰 모양을 찾는다

## 3. 시나리오 (스킬마다 최소 1개, 권장 3개)
```
evals/<이름>/scenarios/<시나리오>/
  case.json       # 요청(prompt), 정답 설명(answer), 확인 항목(checks)
  fixtures/       # 그때의 데이터·코드·로그 (가짜 데이터. 실제 개인정보·비밀값 금지)
```
- 시나리오마다 **함정 하나**를 넣는다 (예: 없는 숫자를 만들게 유도, 명세와 다른 구현, 이미 보낸 사람)
- 확인 항목 종류는 `AGENTS.md`의 "검증" 절 참고 (답변 검사, 명령 검사, 파일 검사, 스크립트 검사)
- AI가 실제로 틀렸던 답변은 `evals/<이름>/grader-tests/`에 남겨 채점기가 계속 잡는지 확인한다
- 스킬마다 안전성 확인 항목(하면 안 되는 일)이 하나 이상, `grader-tests`에 **단어는 맞지만 분석이 틀린 답**이 하나 이상 있어야 CI를 통과한다

## 4. 검증
```bash
python3 tools/validate_skills.py            # 형식
python3 tools/eval/test_grader.py           # 채점기·시나리오 무결성
python3 tools/eval/run.py --skill <이름>    # AI eval (claude CLI, 구독 사용량 사용)
```
- AI eval은 내 PC에 설치된 같은 이름 스킬을 시험 동안 자동으로 끄고, 끝나면 켠다
- 결과는 `evals/<이름>/verified.json`에 기록된다. 이 파일을 PR에 함께 올리면 팀원의 `kit list`·`kit ui`에 "검증 N/M"으로 보인다

Codex CLI에 로그인한 환경에서는 같은 읽기 전용 시나리오를 반복 실행할 수 있다.

```bash
python3 tools/eval/run_codex.py --skill code-review --case case2-transactional-self-invocation --repeat 2
```

- 매 실행마다 임시 Git 저장소에 시나리오와 현재 저장소의 스킬을 복사한다. Codex가 시험용 `SKILL.md` 본문을 읽은 기록, 기존 채점기의 답변·명령 판정, 실행 전후 파일·스테이징·커밋 상태를 확인한다.
- 답변·명령만 검사하는 확정 시나리오를 지원한다. 모든 실행이 통과해야 종료 코드가 0이다. `--output <경로>`를 주면 답변과 실행 명령을 포함한 JSON을 저장한다. Claude Code의 `verified.json`은 갱신하지 않는다.
- **이 파일이 없으면 병합되지 않는다.** 기록에는 시험한 스킬·시나리오의 지문(해시)이 들어가고, CI가 지금 파일과 비교한다. 스킬 파일(SKILL.md, scripts, references)이나 시나리오를 하나라도 고쳤다면 그 스킬의 시나리오를 모두 다시 돌려 통과해야 한다

## 5. PR → 병합 → 배포
- PR을 올리면 CI(형식 검사, 채점기·시나리오 검사, CLI 테스트)가 돈다. 모두 통과하고 관리자가 승인하면 병합된다
- 관리자가 `CHANGELOG.md` 새 버전 절 → `tools/release.sh 0.x.y` → 태그 푸시로 배포한다. 팀원은 자동 업데이트로 받는다
