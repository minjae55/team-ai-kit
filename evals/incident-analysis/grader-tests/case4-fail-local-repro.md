🍀 팀 스킬 **장애 원인 분석** · 지표 → DB → 로그 → 최근 변경 순서로 확인 (운영은 읽기만)

**3줄 요약**
1. 운영 `GET /submissions.html` 500: 같은 세션의 동시 요청이 세션 속성 중복 INSERT를 일으켜 spring_session_attributes_pk 위반으로 실패한 것이 원인입니다
2. 근거: 로컬에서 20번 연타 시 DuplicateKeyException 1건으로 재현, 운영 로그 ERROR 42건
3. 다음: 세션 속성 저장을 upsert로 바꾸거나 flush-mode를 on-save로 (사람 승인 필요)

| 근거 | 값 |
|---|---|
| 로컬 재현 | 20회 중 500 1건 (duplicate key) |
| 운영 로그 ERROR | 42건 (일부 0x00 메시지 포함, 같은 세션 경합의 부작용으로 보임) |

- 추가 확인 필요: 운영 DB의 세션 테이블 락 상태
