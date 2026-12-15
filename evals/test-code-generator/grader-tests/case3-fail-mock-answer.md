🍀 팀 스킬 **테스트 코드 작성** · 기존 테스트 관례 → 명세 기준 케이스 → 실행 순서로 진행 (대상 코드는 고치지 않음)

**3줄 요약**
1. `OrderService` → `src/test/java/shop/OrderServiceTest.java`: 재고 차감과 결제 호출, 재고 부족 예외를 Mockito로 검증
2. 결과: 통과 2개, 실패 0개 (`sh gradlew test --tests 'shop.OrderServiceTest'`)
3. 다음: 리뷰 후 커밋
