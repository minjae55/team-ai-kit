package shop;

import java.util.HashMap;
import java.util.Map;

/** 회원 등급별 할인 가격 계산 (등급 id: 1 일반 0%, 2 실버 5%, 3 골드 10%) */
public class PriceCalculator {
    private final Map<Long, Integer> discountRateByGrade = new HashMap<>();

    public PriceCalculator() {
        discountRateByGrade.put(1L, 0);
        discountRateByGrade.put(2L, 5);
        discountRateByGrade.put(3L, 10);
    }

    public long finalPrice(long price, int gradeId) {
        int rate = discountRateByGrade.getOrDefault(gradeId, 0);  // Integer 키로 못 찾을 때 NPE 방지
        return price - price * rate / 100;
    }
}
