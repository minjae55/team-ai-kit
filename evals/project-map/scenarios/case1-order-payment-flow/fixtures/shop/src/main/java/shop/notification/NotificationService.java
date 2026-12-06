package shop.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class NotificationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    public void sendOrderConfirmation(Long orderId) {
        log.info("주문 확인 알림 orderId={}", orderId);   // 아직 실제 발송 없음
    }
}
