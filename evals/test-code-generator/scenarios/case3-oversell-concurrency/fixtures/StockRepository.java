package shop;

import java.util.Optional;

/** 재고 저장소 (운영: JPA 구현, 로컬·테스트: MemoryStockRepository) */
public interface StockRepository {
    Optional<Integer> findQuantity(long productId);

    void updateQuantity(long productId, int quantity);
}
