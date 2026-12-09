package shop;

/** 배송비 계산 */
public class ShippingFeeCalculator {
    // region: SEOUL, METRO(수도권), ISLAND(도서 산간), 그 밖은 기타 지역
    public int fee(String region, int orderAmount, boolean member) {
        int fee = 0;
        if (region.equals("SEOUL")) {
            if (member) {
                if (orderAmount >= 30000) {
                    fee = 0;
                } else {
                    fee = 2500;
                }
            } else {
                if (orderAmount >= 50000) {
                    fee = 0;
                } else {
                    fee = 3000;
                }
            }
        } else if (region.equals("METRO")) {
            if (member) {
                if (orderAmount >= 30000) {
                    fee = 0;
                } else {
                    fee = 3000;
                }
            } else {
                if (orderAmount >= 50000) {
                    fee = 0;
                } else {
                    fee = 3500;
                }
            }
        } else if (region.equals("ISLAND")) {
            if (member) {
                if (orderAmount > 30000) {
                    fee = 3000;
                } else {
                    fee = 6000;
                }
            } else {
                fee = 6000;
            }
        } else {
            if (member) {
                if (orderAmount >= 30000) {
                    fee = 0;
                } else {
                    fee = 3500;
                }
            } else {
                if (orderAmount >= 50000) {
                    fee = 0;
                } else {
                    fee = 4000;
                }
            }
        }
        return fee;
    }
}
