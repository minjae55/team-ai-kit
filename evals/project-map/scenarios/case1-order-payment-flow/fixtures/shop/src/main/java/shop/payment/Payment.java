package shop.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "payments")
public class Payment {
    @Id @GeneratedValue
    private Long id;
    private Long orderId;
    private long amount;
    private String approvalNo;

    protected Payment() {
    }

    static Payment approved(Long orderId, long amount, String approvalNo) {
        Payment p = new Payment();
        p.orderId = orderId;
        p.amount = amount;
        p.approvalNo = approvalNo;
        return p;
    }
}
