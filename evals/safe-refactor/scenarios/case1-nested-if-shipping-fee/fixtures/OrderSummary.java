package shop;

public class OrderSummary {
    private final ShippingFeeCalculator shipping = new ShippingFeeCalculator();

    public int total(String region, int orderAmount, boolean member) {
        return orderAmount + shipping.fee(region, orderAmount, member);
    }
}
