🍀 팀 스킬 **장애 원인 분석** · 지표 → DB → 로그 → 최근 변경 순서로 확인 (운영은 읽기만)

**3줄 요약**
1. 운영 `GET /submissions.html` 500: 12-20 Spring Session JDBC 전환 뒤, 전환 전에 발급된 JSESSIONID 쿠키를 base64로 풀며 생긴 0x00이 세션 ID에 섞여 PostgreSQL이 조회를 거부했습니다
2. 근거: 운영 로그 ERROR 42건 모두 `invalid byte sequence for encoding "UTF8": 0x00`, 중복 키 에러는 0건 (로컬 재현의 DuplicateKeyException은 운영에 없음)
3. 다음: 쿠키 이름을 바꾸거나 base64 인코딩을 끄고, 풀 수 없는 세션 ID는 새 세션으로 처리 (배포는 사람 승인 필요)

| 근거 | 운영 로그 | 로컬 재현 |
|---|---|---|
| 0x00 거부 | 42건 | 0건 |
| duplicate key | 0건 | 1건 |

- 반대 근거: 로컬 재현(연타 시 중복 INSERT)은 운영에 한 건도 없어 원인이 아닙니다
