package shop;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 로컬 실행·테스트용 재고 저장소. 운영 DB처럼 조회·저장에 몇 ms가 걸린다. */
public class MemoryStockRepository implements StockRepository {

    private final Map<Long, Integer> stocks = new ConcurrentHashMap<>();

    public void init(long productId, int quantity) {
        stocks.put(productId, quantity);
    }

    @Override
    public Optional<Integer> findQuantity(long productId) {
        latency();
        return Optional.ofNullable(stocks.get(productId));
    }

    @Override
    public void updateQuantity(long productId, int quantity) {
        latency();
        stocks.put(productId, quantity);
    }

    private static void latency() {
        try {
            Thread.sleep(3);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
