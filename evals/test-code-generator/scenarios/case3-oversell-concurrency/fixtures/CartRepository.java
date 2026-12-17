package shop;

import java.util.Optional;

public interface CartRepository {
    Optional<Integer> findQuantity(long userId, long productId);

    void save(long userId, long productId, int quantity);
}
