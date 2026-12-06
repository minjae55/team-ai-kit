package shop.order;

public record OrderResponse(Long orderId, long amount) {
    static OrderResponse from(Order order) {
        return new OrderResponse(order.getId(), order.getAmount());
    }
}
