# 이미 쓰는 릴리스 도구가 있을 때

`collect.py` 출력의 "이미 쓰는 릴리스 도구" 줄을 보고 아래를 따른다. 도구가 맡은 일을 다시 하지 않는다 (같은 내용이 두 번 기록되거나 도구가 덮어쓴다).

| 발견한 것 | 그 도구가 하는 일 | 이 스킬이 할 일 |
|---|---|---|
| release-please (`release-please-config.json`, `.release-please-manifest.json`) | 릴리스 PR로 CHANGELOG.md·버전·태그·Release를 만든다 | **CHANGELOG.md를 고치지 않는다.** 기능 단위로 묶은 사용자용 노트를 답변으로 주고, 릴리스 PR 설명이나 Release 본문에 붙여 넣을지 묻는다 |
| semantic-release (`.releaserc*`, `release.config.*`, `package.json`의 `release` 또는 의존성) | 커밋으로 버전을 정하고 CHANGELOG·Release를 만든다 | release-please와 같다. 다음 버전은 그 도구가 정하므로 제안하지 않는다 |
| changesets (`.changeset/config.json`) | 변경 파일(.changeset/*.md)로 CHANGELOG를 만든다 | CHANGELOG.md를 고치지 않는다. 노트만 답변으로 준다 |
| git-cliff (`cliff.toml`) | 설정대로 CHANGELOG를 만든다 | 사람이 git-cliff 결과를 다듬어 달라고 하면 그 결과를 기능 단위로 묶어 고친다. 아니면 git-cliff 실행 명령만 알려 준다 |
| Release를 만드는 워크플로 (`.github/workflows/*`에 `gh release create`, `action-gh-release` 등) | 태그를 푸시하면 Release를 만든다 (CHANGELOG 절을 쓰는 경우가 많음) | CHANGELOG.md까지만 반영하고 **Release는 만들지 않는다.** "태그를 푸시하면 워크플로가 Release를 만들어요"라고 알린다. 워크플로가 무엇을 Release 본문으로 쓰는지 파일을 읽어 확인한다 |
| 없음 | — | SKILL.md의 전체 흐름 (CHANGELOG 반영 → 승인 시 Release 초안) |

- 여러 개가 함께 나오면 가장 많은 일을 맡은 도구(release-please·semantic-release)를 기준으로 한다.
- 도구 설정을 바꾸거나 새 도구를 설치하자고 먼저 제안하지 않는다. 사람이 물으면 장단점만 알려 준다.
