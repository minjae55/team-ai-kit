# 기본 릴리스 노트 양식 (프로젝트에 CHANGELOG 형식이 없을 때)

CHANGELOG.md가 이미 있으면 그 형식을 따른다. 이 양식은 처음 만들 때만 쓴다.

## CHANGELOG.md (사용자용)
```markdown
# 변경 기록

버전마다 맨 위에 한 절을 추가한다. 쓰는 사람이 알아야 할 변화만 쓴다.

## v1.3.0 (2026-12-24)
### ⚠️ 업데이트 전에 할 일
- 쿠폰 API 응답의 `discount` 필드가 `discountAmount`로 바뀌었어요. 앱은 새 이름을 읽어야 해요 (#45)
- DB 마이그레이션 `V7__add_coupon_expiry.sql`이 함께 배포돼요. 배포 전에 적용 순서를 확인하세요 (a1b2c3d)

### 새 기능
- 쿠폰을 주문할 때 적용할 수 있어요. 만료된 쿠폰은 고를 수 없어요 (#41, #43)

### 고친 것
- 주문을 취소해도 재고가 돌아오지 않던 문제를 고쳤어요 (#44)

### 바뀐 것
- 상품 목록 조회가 페이지 단위로 나와요 (b2c3d4e)
```
- 분류 순서: 업데이트 전에 할 일 → 새 기능 → 고친 것 → 바뀐 것(성능 포함) → 보안. 항목이 없는 분류는 뺀다
- 문장은 결과 중심으로 쓴다 ("~할 수 있어요", "~를 고쳤어요"). 커밋 제목을 그대로 옮기지 않는다
- 근거는 항목 끝 괄호에 PR 번호(있으면)나 짧은 해시를 쓴다
- 성능 숫자는 커밋·PR에 측정 기록이 있을 때만 쓴다

## GitHub Release 본문
CHANGELOG 절 내용을 그대로 쓰고, 아래에 개발자용을 접어서 붙인다.
```markdown
(사용자용 절 본문)

<details><summary>개발자용</summary>

#### 마이그레이션·설정
- `src/main/resources/db/migration/V7__add_coupon_expiry.sql` — coupons.expires_at 추가 (a1b2c3d)
- `application.yml`: `coupon.max-per-order` 새 설정, 기본 1 (c3d4e5f)

#### 전체 변경
- feat(coupon): 쿠폰 적용 API, 만료 검사, 테스트 (#41: a1b2c3d, d4e5f6a / #43: e5f6a7b)
- fix(order): 취소 때 재고 복구 (#44: f6a7b8c)
- refactor: OrderService 할인 계산 분리 (a7b8c9d)

#### 규칙 밖 커밋 (분류한 근거)
- b8c9d0e "수정함" → 바뀐 파일이 쿠폰 검증 테스트뿐이라 쿠폰 기능에 포함
</details>
```

## 제외 목록 (사람 확인용, 어디에도 넣지 않음)
```markdown
제외:
- c9d0e1f chore: 버전 1.3.0 — 버전 올리기
- d0e1f2a / e1f2a3b — 같은 변경을 넣었다가 되돌림(revert)
```
