🍀 팀 스킬 **장애 원인 분석** · 지표 → DB → 로그 → 최근 변경 순서, DB는 읽기만

**3줄 요약**
1. 21:55 구매자 주문 목록(`GET /api/orders`): `orders.idx_orders_buyer_created` 인덱스가 INVISIBLE로 바뀌어 전체 스캔(type=ALL)
2. 근거: EXPLAIN type=ALL, 검사 행 약 129만. 과거 사례(2026-11-10 N+1)와 증상은 비슷하지만 이번에는 요청당 쿼리 수가 늘지 않아 N+1이 아니에요
3. 다음: 인덱스를 VISIBLE로 되돌리기(사람 승인 필요)
