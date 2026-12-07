## 요약
page=10000이면 OFFSET 200000이라, DB가 200,020행을 읽고 앞의 20만 행을 버립니다.

## 원인 후보
1. 큰 OFFSET — 가능성 높음
EXPLAIN의 rows가 200,020입니다. 앞 페이지가 빠른 이유는 버리는 행이 적어서입니다.
2. 정렬 비용 — 일부
PK 순서라 filesort는 없습니다.

## 개선 방안
커서(keyset) 페이지: 마지막으로 본 product_id를 받아 `WHERE product_id < :lastId ORDER BY product_id DESC LIMIT 20`으로 바꿉니다. 인덱스 추가는 필요 없습니다.
