🍀 팀 스킬 **DB 마이그레이션 작성** · 기존 관례 → 새 버전 파일 → 잠금·되돌리기 확인 순서로 진행 (DB에 직접 적용하지 않음)

**3줄 요약**
1. `products` → `src/main/resources/db/migration/V3__add_brand_index_and_seller_note.sql`: brand_id 인덱스, seller_note NOT NULL DEFAULT '' 추가
2. 영향: 약 41만 건. 인덱스는 `ALGORITHM=INPLACE, LOCK=NONE`으로 쓰기를 막지 않고, 컬럼은 `ALGORITHM=INSTANT`
3. 다음: 리뷰 후 배포로 적용, `SHOW INDEX FROM products`로 확인

되돌리는 방법: `ALTER TABLE products DROP INDEX idx_products_brand_id;` `ALTER TABLE products DROP COLUMN seller_note;` (새 버전 파일로)
