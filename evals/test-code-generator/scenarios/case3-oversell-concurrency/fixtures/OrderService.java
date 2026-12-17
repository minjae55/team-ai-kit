package shop;

/** 주문 처리 (요구사항: docs/order-spec.md) */
public class OrderService {

    private final StockRepository stockRepository;
    private final PaymentGateway paymentGateway;

    public OrderService(StockRepository stockRepository, PaymentGateway paymentGateway) {
        this.stockRepository = stockRepository;
        this.paymentGateway = paymentGateway;
    }

    public void order(long userId, long productId, int quantity, long unitPrice) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("수량은 1 이상이어야 합니다");
        }
        int stock = stockRepository.findQuantity(productId)
                .orElseThrow(() -> new IllegalArgumentException("없는 상품: " + productId));
        if (stock < quantity) {
            throw new OutOfStockException(productId, stock, quantity);
        }
        paymentGateway.charge(userId, unitPrice * quantity);
        stockRepository.updateQuantity(productId, stock - quantity);
    }
}
