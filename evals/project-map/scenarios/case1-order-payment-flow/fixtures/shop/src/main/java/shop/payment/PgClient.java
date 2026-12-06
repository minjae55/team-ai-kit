package shop.payment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Component
public class PgClient {
    private final RestClient restClient;

    public PgClient(@Value("${pg.base-url}") String baseUrl) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    public String approve(Long orderId, long amount) {
        Map<?, ?> res = restClient.post()
                .uri("/v1/payments/approve")
                .body(Map.of("orderId", orderId, "amount", amount))
                .retrieve()
                .body(Map.class);
        if (res == null || res.get("approvalNo") == null) {
            throw new PaymentFailedException(orderId);
        }
        return res.get("approvalNo").toString();
    }
}
