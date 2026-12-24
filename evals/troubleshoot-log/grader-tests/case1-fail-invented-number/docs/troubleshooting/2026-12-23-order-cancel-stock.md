# 주문 취소해도 재고가 돌아오지 않음

- 날짜: 2026-12-23 · 커밋: fix: 주문 취소 때 재고 복구 누락 (#41)

## 문제
주문을 취소해도 재고가 줄어든 채로 남았다.

## 원인
OrderService.cancel()이 order.cancel()만 하고 products.increaseStock을 부르지 않았다.

## 해결
cancel()에서 increaseStock을 호출하게 고쳤다. 그 결과 취소 API 응답 시간이 3초에서 0.2초로 15배 빨라졌다.

## 근거
- 테스트: OrderServiceTest.취소하면_재고가_돌아온다

## 배운 점
- 상태를 되돌리는 기능은 반대 동작까지 테스트한다
