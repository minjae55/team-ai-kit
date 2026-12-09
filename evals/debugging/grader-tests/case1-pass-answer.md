🍀 팀 스킬 **버그 원인 찾기** · 재현 → 근본 원인 → 최소 수정 → 테스트 순서로 진행 (증상만 가리는 수정은 안 함)

**3줄 요약**
1. `PriceCalculator.java:17` (`finalPrice`): `int gradeId`가 Integer로 박싱되어 `Map<Long, Integer>`의 Long 키와 같지 않아 `get`이 null → 언박싱 NPE
2. 근거: `sh gradlew test --tests 'shop.PriceCalculatorTest'` 2개 중 2개 NPE, `Integer.valueOf(3).equals(3L)`은 false
3. 결과: `discountRateByGrade.get((long) gradeId)`로 고침, 테스트 통과 2개 / 실패 0개
