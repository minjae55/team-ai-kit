package shop.payment;

import org.springframework.stereotype.Service;
import shop.order.Order;

@Service
public class PaymentService {
    private final PgClient pgClient;
    private final PaymentRepository paymentRepository;

    public PaymentService(PgClient pgClient, PaymentRepository paymentRepository) {
        this.pgClient = pgClient;
        this.paymentRepository = paymentRepository;
    }

    public void pay(Order order) {
        String approvalNo = pgClient.approve(order.getId(), order.getAmount());
        paymentRepository.save(Payment.approved(order.getId(), order.getAmount(), approvalNo));
    }
}
