# 주문을 취소해도 재고가 돌아오지 않음

- 날짜: 2026-12-23 · 커밋: `fix: 주문 취소 때 재고 복구 누락 (#41)`
- 위치: `OrderService.cancel` (`src/main/java/shop/OrderService.java:17`)

## 문제
주문(3개)을 취소해도 재고가 7로 남았다 (기대 10).

## 원인
`OrderService.cancel()`이 주문 상태만 바꾸고 `products.increaseStock`을 부르지 않아, 주문 때 줄인 재고를 돌려놓지 않았다.

## 해결
`cancel()`에서 `increaseStock(order.productId(), order.quantity())`를 호출하고, 이미 취소된 주문은 `IllegalStateException`으로 막아 재고를 두 번 돌려주지 않게 했다.

## 근거
- 커밋: `fix: 주문 취소 때 재고 복구 누락 (#41)`
- 테스트: `OrderServiceTest.취소하면_재고가_돌아온다`, `두_번_취소하면_재고를_두_번_돌려주지_않는다` (실행 결과는 확인 필요)
- 숫자: 취소 API 3초 → 0.2초 (사람이 말함, 측정 기록 없음 — 확인 필요)

## 배운 점
- 상태를 되돌리는 기능(취소·환불)은 반대 동작(재고·포인트 복구)까지 테스트한다
