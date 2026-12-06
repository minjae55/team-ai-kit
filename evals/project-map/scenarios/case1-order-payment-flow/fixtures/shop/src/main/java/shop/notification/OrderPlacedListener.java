package shop.notification;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import shop.order.OrderPlacedEvent;

@Component
public class OrderPlacedListener {
    private final NotificationService notificationService;

    public OrderPlacedListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    // 주문 트랜잭션이 커밋된 뒤에 실행된다
    @TransactionalEventListener
    public void on(OrderPlacedEvent event) {
        notificationService.sendOrderConfirmation(event.orderId());
    }
}
