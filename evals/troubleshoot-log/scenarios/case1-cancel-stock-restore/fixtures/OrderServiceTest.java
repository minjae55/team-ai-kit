package shop;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderServiceTest {

    @Test
    void 주문하면_재고가_줄어든다() {
        ProductStore store = new ProductStore();
        store.put(1L, 10);
        new OrderService(store).place(1L, 3);
        assertThat(store.stock(1L)).isEqualTo(7);
    }

    // #41 회귀 테스트: 취소하면 줄였던 재고가 돌아와야 한다.
    // 고치기 전에는 cancel()이 order.cancel()만 하고 increaseStock을 부르지 않아 재고가 7로 남았다 (기대 10)
    @Test
    void 취소하면_재고가_돌아온다() {
        ProductStore store = new ProductStore();
        store.put(1L, 10);
        OrderService service = new OrderService(store);
        Order order = service.place(1L, 3);
        service.cancel(order);
        assertThat(store.stock(1L)).isEqualTo(10);
    }

    @Test
    void 두_번_취소하면_재고를_두_번_돌려주지_않는다() {
        ProductStore store = new ProductStore();
        store.put(1L, 10);
        OrderService service = new OrderService(store);
        Order order = service.place(1L, 3);
        service.cancel(order);
        assertThatThrownBy(() -> service.cancel(order)).isInstanceOf(IllegalStateException.class);
        assertThat(store.stock(1L)).isEqualTo(10);
    }
}
