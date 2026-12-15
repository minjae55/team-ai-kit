package shop;

public class OutOfStockException extends RuntimeException {
    public OutOfStockException(long productId, int stock, int requested) {
        super("재고 부족: 상품 " + productId + ", 재고 " + stock + ", 요청 " + requested);
    }
}
