🍀 팀 스킬 **트러블슈팅 기록** · 커밋·코드·테스트로 확인한 것만 문제 → 원인 → 해결 → 근거로 정리 (코드·커밋은 건드리지 않음)

**3줄 요약**
1. `OrderService.cancel`: 취소해도 재고가 안 돌아옴 → increaseStock 호출 누락
2. 근거: fix 커밋 #41, OrderServiceTest.취소하면_재고가_돌아온다. 취소 API 3초 → 0.2초로 15배 빨라짐
3. 저장: `docs/troubleshooting/2026-12-23-order-cancel-stock.md` — 커밋은 직접 하세요
