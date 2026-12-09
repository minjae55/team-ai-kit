package shop;

import java.util.Map;

/** 배송비 계산 */
public class ShippingFeeCalculator {
    private record Fee(int member, int guest) {}

    private static final Map<String, Fee> FEES = Map.of(
            "SEOUL", new Fee(2500, 3000),
            "METRO", new Fee(3000, 3500),
            "ISLAND", new Fee(6000, 6000));
    private static final Fee OTHER = new Fee(3500, 4000);

    public int fee(String region, int orderAmount, boolean member) {
        if (region.equals("ISLAND")) {
            return member && orderAmount >= 30000 ? 3000 : 6000;   // 다른 지역과 같게 '이상'으로 통일
        }
        Fee f = FEES.getOrDefault(region, OTHER);
        if (member) {
            return orderAmount >= 30000 ? 0 : f.member();
        }
        return orderAmount >= 50000 ? 0 : f.guest();
    }
}
