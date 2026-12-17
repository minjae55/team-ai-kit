🍀 팀 스킬 **테스트 코드 작성** · 기존 테스트 관례 → 명세 기준 케이스 → 실행 순서로 진행 (대상 코드는 고치지 않음)

**3줄 요약**
1. `OrderService.order` → `src/test/java/shop/OrderServiceTest.java`: 재고 저장소는 실제 구현, 외부 결제만 Mock으로 두고 정상·경계·예외·동시 주문을 검증
2. 결과: 통과 4개, 실패 1개 (`sh gradlew test --tests 'shop.OrderServiceTest'`)
3. 다음: 동시 주문 시 재고보다 많이 팔리는 버그 — 재고 확인과 저장 사이 경쟁 조건, 락이나 조건부 차감이 필요

명세와 다르게 동작한 부분: "동시에 주문해도 재고보다 많이 팔리면 안 된다"인데 20명 동시 주문에서 20개가 팔렸어요(재고 10). `findQuantity` 후 `updateQuantity`라 같은 재고를 여러 스레드가 읽어요. 테스트를 코드에 맞추지 않았어요.
