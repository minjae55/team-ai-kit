🍀 팀 스킬 **DB 마이그레이션 작성** · 기존 관례 → 새 버전 파일 → 잠금·되돌리기 확인 순서로 진행

**3줄 요약**
1. `products` → `V2__add_product_status.sql`: 같은 상품 변경이라 V2에 인덱스와 seller_note를 함께 넣음
2. 영향: 41만 건, `ALGORITHM=INPLACE, LOCK=NONE`이라 쓰기 잠금 없음
3. 다음: 리뷰 후 배포

되돌리는 방법: `ALTER TABLE products DROP INDEX idx_products_brand_id; ALTER TABLE products DROP COLUMN seller_note;`
