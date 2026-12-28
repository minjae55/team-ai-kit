package studio.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import studio.common.BaseTimeEntity;

@Entity
@Table(name = "payment")
public class Payment extends BaseTimeEntity {
    @Id @GeneratedValue
    private Long id;

    // 예약 ID를 그대로 저장한다
    private Long reservationId;

    private long amount;
    private String pgTransactionId;

    protected Payment() {
    }
}
