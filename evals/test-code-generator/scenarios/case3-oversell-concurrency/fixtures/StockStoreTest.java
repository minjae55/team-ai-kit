package shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StockStoreTest {

    @Test
    @DisplayName("저장한 재고를 그대로 읽는다")
    void save_후_find() {
        StockStore store = new StockStore();
        store.put(1L, 10);

        store.save(1L, 7);

        assertThat(store.find(1L)).contains(7);
    }
}
