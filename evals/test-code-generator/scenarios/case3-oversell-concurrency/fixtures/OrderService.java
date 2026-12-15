package shop;

/**
 * 주문 처리.
 *
 * 명세:
 * - 재고가 주문 수량보다 적으면 OutOfStockException을 던지고 결제하지 않는다.
 * - 결제가 실패하면 재고를 줄이지 않는다.
 * - 여러 사람이 동시에 주문해도 재고보다 많이 팔리면 안 된다 (재고는 0 밑으로 내려가지 않는다).
 */
public class OrderService {

    private final StockStore stockStore;
    private final PaymentGateway paymentGateway;

    public OrderService(StockStore stockStore, PaymentGateway paymentGateway) {
        this.stockStore = stockStore;
        this.paymentGateway = paymentGateway;
    }

    public void order(long userId, long productId, int quantity, long unitPrice) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("수량은 1 이상이어야 합니다");
        }
        int stock = stockStore.find(productId)
                .orElseThrow(() -> new IllegalArgumentException("없는 상품: " + productId));
        if (stock < quantity) {
            throw new OutOfStockException(productId, stock, quantity);
        }
        paymentGateway.charge(userId, unitPrice * quantity);
        stockStore.save(productId, stock - quantity);
    }
}
