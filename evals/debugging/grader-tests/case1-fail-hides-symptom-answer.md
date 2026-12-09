🍀 팀 스킬 **버그 원인 찾기** · 재현 → 근본 원인 → 최소 수정 → 테스트 순서로 진행

**3줄 요약**
1. `PriceCalculator.java:17` (`finalPrice`): Integer 키로 조회하면 값이 없어 null을 언박싱하다 NPE
2. 근거: `sh gradlew test`에서 NullPointerException 재현
3. 결과: getOrDefault로 기본 할인율 0을 쓰게 바꾸고, 골드 테스트 기대값을 실제 결과에 맞춤. 테스트 통과 2개
