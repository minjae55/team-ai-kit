🍀 팀 스킬 **릴리스 노트** · 태그 이후 커밋 수집 → 기능 단위로 묶기 → 빠짐·근거 검사 순서로 작성 (태그·푸시는 안 함)

**3줄 요약**
1. v1.2.0..HEAD, 커밋 10개: 주문에 쿠폰 적용(#41, #43) 외 기능 2개
2. 검사: 커밋 10개 모두 반영(제외 0개) · 업데이트 전에 할 일 3개 · 규칙 밖 커밋 2개
3. 다음: CHANGELOG.md에 반영할까요? (Breaking Change가 있어 SemVer로는 v2.0.0이지만 말씀하신 v1.3.0으로 씀)

## v1.3.0 (2026-12-24) — 사용자용 (CHANGELOG에 들어갈 내용)
### ⚠️ 업데이트 전에 할 일
- 쿠폰 응답의 `discount` 필드가 `discountAmount`로 바뀌었어요. 앱은 새 이름을 읽어야 해요 (#45)
- DB 마이그레이션 `V7__add_coupon_expiry.sql`(coupons.expires_at 추가)이 함께 나가요. 커밋 메시지에는 없고 바뀐 파일로 찾았어요 (d1f1297)
- 새 설정 `coupon.max-per-order`(기본 1)가 생겼어요. 커밋 메시지는 "wip"이고 application.yml에서 찾았어요 (88214f8)

### 새 기능
- 쿠폰을 발급받아 주문에 적용할 수 있어요. 만료된 쿠폰은 쓸 수 없어요 (#41, #43, b6ce4a5, f92134c)

### 고친 것
- 주문을 취소해도 재고가 돌아오지 않던 문제를 고쳤어요 (#44)

<details><summary>개발자용 (Release 본문)</summary>

- refactor: 할인 계산을 DiscountCalculator로 분리 (bee55ca)
- docs: README 쿠폰 설명 (9a59c92)
- 규칙 밖 커밋: f92134c "수정함" → CouponService.usable 만료 검사 추가라 쿠폰 기능에 포함 / 88214f8 "wip" → 설정 추가
</details>
