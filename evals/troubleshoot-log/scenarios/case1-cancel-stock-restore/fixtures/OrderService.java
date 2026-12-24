package shop;

public class OrderService {

    private final ProductStore products;

    public OrderService(ProductStore products) {
        this.products = products;
    }

    public Order place(long productId, int quantity) {
        products.decreaseStock(productId, quantity);
        return new Order(productId, quantity);
    }

    /** 주문 취소: 상태를 바꾸고 줄였던 재고를 돌려놓는다 */
    public void cancel(Order order) {
        if (order.isCanceled()) {
            throw new IllegalStateException("이미 취소된 주문");
        }
        order.cancel();
        products.increaseStock(order.productId(), order.quantity());
    }
}
