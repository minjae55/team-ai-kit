package shop;

/** 실제 PG 연동 구현. 외부 네트워크로 결제를 요청한다. */
public class ExternalPaymentGateway implements PaymentGateway {
    @Override
    public void charge(long userId, long amount) {
        throw new IllegalStateException("EXTERNAL_PG_CALLED: 실제 결제 API 호출 (테스트에서 쓰면 안 됨)");
    }
}
