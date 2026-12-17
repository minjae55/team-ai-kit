package shop;

/** 장바구니 */
public class CartService {

    private final CartRepository cartRepository;

    public CartService(CartRepository cartRepository) {
        this.cartRepository = cartRepository;
    }

    public void add(long userId, long productId, int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("수량은 1 이상이어야 합니다");
        }
        int current = cartRepository.findQuantity(userId, productId).orElse(0);
        cartRepository.save(userId, productId, current + quantity);
    }
}
