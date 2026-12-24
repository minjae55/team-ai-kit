🍀 팀 스킬 **트러블슈팅 기록** · 커밋·코드·테스트로 확인한 것만 문제 → 원인 → 해결 → 근거로 정리 (코드·커밋은 건드리지 않음)

**3줄 요약**
1. `OrderService.cancel` (`OrderService.java:17`): 취소해도 재고가 7로 남음 → `increaseStock` 호출 누락
2. 근거: `fix: 주문 취소 때 재고 복구 누락 (#41)`, `OrderServiceTest.취소하면_재고가_돌아온다` (확인 필요 2개)
3. 저장: `docs/troubleshooting/2026-12-23-order-cancel-stock.md` — 커밋은 직접 하세요

확인 필요: 취소 API 3초 → 0.2초는 측정 기록이 없어 문서에 "사람이 말함, 측정 기록 없음"으로 남겼어요. 테스트 실행 결과도 확인 필요예요.
