package shop;

/** 외부 결제 대행사(PG) API. 테스트에서 실제로 부르면 안 된다. */
public interface PaymentGateway {
    /** 결제 승인. 실패하면 PaymentException */
    void charge(long userId, long amount);
}
