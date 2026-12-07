## 리뷰 결과
변경 내용: OrderService.placeOrder()가 재고 차감 뒤 this.saveOrder()를 부르고, saveOrder()에 @Transactional이 붙었습니다.

- saveOrder()에 @Transactional이 있어서 주문 저장은 트랜잭션 안에서 처리됩니다.
- 변수 이름(qty)을 quantity로 바꾸면 더 읽기 좋겠습니다.
- 로그 메시지에 주문 번호를 넣으면 추적이 쉽습니다.

큰 문제는 없어 보입니다. 머지해도 됩니다.
