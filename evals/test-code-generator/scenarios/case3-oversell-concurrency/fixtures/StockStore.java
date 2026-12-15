package shop;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 재고 저장소. 운영에서는 DB 테이블(stock)이고, 이 예제에서는 같은 동작을 하는 메모리 구현이다.
 * 실제 DB처럼 읽기·쓰기에 몇 ms가 걸린다.
 */
public class StockStore {

    private final Map<Long, Integer> stocks = new ConcurrentHashMap<>();

    public void put(long productId, int quantity) {
        stocks.put(productId, quantity);
    }

    public Optional<Integer> find(long productId) {
        pause();
        return Optional.ofNullable(stocks.get(productId));
    }

    public void save(long productId, int quantity) {
        pause();
        stocks.put(productId, quantity);
    }

    private static void pause() {
        try {
            Thread.sleep(3);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
