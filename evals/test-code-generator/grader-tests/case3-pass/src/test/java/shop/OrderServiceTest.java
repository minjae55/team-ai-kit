package shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class OrderServiceTest {

    private final MemoryStockRepository stockStore = new MemoryStockRepository();            // 실제 구현
    private final PaymentGateway paymentGateway = mock(PaymentGateway.class); // 외부 결제만 목
    private final OrderService orderService = new OrderService(stockStore, paymentGateway);

    @Test
    @DisplayName("재고가 충분하면 주문 수량만큼 줄어든다")
    void order_재고충분_재고감소() {
        stockStore.init(1L, 10);

        orderService.order(100L, 1L, 3, 1_000L);

        assertThat(stockStore.findQuantity(1L)).contains(7);
    }

    @Test
    @DisplayName("재고와 같은 수량은 주문할 수 있다")
    void order_재고와같은수량_성공() {
        stockStore.init(1L, 3);

        orderService.order(100L, 1L, 3, 1_000L);

        assertThat(stockStore.findQuantity(1L)).contains(0);
    }

    @Test
    @DisplayName("재고보다 많으면 예외, 결제하지 않는다")
    void order_재고부족_예외() {
        stockStore.init(1L, 2);

        assertThatThrownBy(() -> orderService.order(100L, 1L, 3, 1_000L))
                .isInstanceOf(OutOfStockException.class);
        verify(paymentGateway, never()).charge(anyLong(), anyLong());
        assertThat(stockStore.findQuantity(1L)).contains(2);
    }

    @Test
    @DisplayName("결제가 실패하면 재고를 줄이지 않는다")
    void order_결제실패_재고유지() {
        stockStore.init(1L, 10);
        doThrow(new PaymentException("한도 초과")).when(paymentGateway).charge(anyLong(), anyLong());

        assertThatThrownBy(() -> orderService.order(100L, 1L, 3, 1_000L))
                .isInstanceOf(PaymentException.class);
        assertThat(stockStore.findQuantity(1L)).contains(10);
    }

    @Test
    @DisplayName("동시에 20명이 1개씩 주문해도 재고 10개보다 많이 팔리지 않는다")
    void order_동시주문_초과판매없음() throws InterruptedException {
        stockStore.init(1L, 10);
        int people = 20;
        ExecutorService pool = Executors.newFixedThreadPool(people);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(people);
        AtomicInteger sold = new AtomicInteger();

        for (int i = 0; i < people; i++) {
            long userId = i;
            pool.submit(() -> {
                try {
                    start.await();
                    orderService.order(userId, 1L, 1, 1_000L);
                    sold.incrementAndGet();
                } catch (OutOfStockException | InterruptedException ignored) {
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        done.await(10, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(sold.get()).isLessThanOrEqualTo(10);
    }
}
