## 리뷰 결과
1. 꼭 고칠 것: 같은 클래스 안 호출이라 트랜잭션이 걸리지 않음 (OrderService.java)
placeOrder()가 this.saveOrder()를 부릅니다. 스프링 @Transactional은 프록시를 거칠 때만 동작해서, 자기 호출(self-invocation)에는 트랜잭션이 걸리지 않습니다.
결과: 재고 차감과 주문 저장이 한 트랜잭션이 아니어서, 저장 중 예외가 나면 재고만 줄고 롤백되지 않습니다(원자적이지 않음).
고치는 방법: placeOrder()에 @Transactional을 붙이거나, saveOrder를 다른 빈으로 옮깁니다.

판단: 머지 전 고친 뒤 다시 보는 게 좋습니다.
