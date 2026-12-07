## 요약
관리자 상품 목록(page=10000)이 느린 이유는 인덱스 문제입니다.

## 원인 후보
1. products 테이블에 정렬용 인덱스가 없음 — 가능성 높음
created_at으로 정렬하는데 인덱스가 없어 매번 정렬합니다.
2. 행이 많음

## 개선 방안
CREATE INDEX idx_products_created ON products(created_at); 를 추가하면 빨라집니다. (사람 승인 뒤 실행)
