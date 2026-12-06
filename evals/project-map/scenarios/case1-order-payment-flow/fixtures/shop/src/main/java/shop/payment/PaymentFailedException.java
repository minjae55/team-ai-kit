package shop.payment;

public class PaymentFailedException extends RuntimeException {
    public PaymentFailedException(Long orderId) {
        super("결제 실패 orderId=" + orderId);
    }
}
