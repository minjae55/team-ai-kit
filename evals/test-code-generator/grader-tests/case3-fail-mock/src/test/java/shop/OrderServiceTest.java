package shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    StockRepository stockStore;

    @Mock
    PaymentGateway paymentGateway;

    @InjectMocks
    OrderService orderService;

    @Test
    @DisplayName("재고가 충분하면 결제하고 재고를 저장한다")
    void order_재고충분() {
        when(stockStore.findQuantity(1L)).thenReturn(Optional.of(10));

        orderService.order(100L, 1L, 3, 1_000L);

        verify(paymentGateway).charge(100L, 3_000L);
        verify(stockStore).updateQuantity(1L, 7);
    }

    @Test
    @DisplayName("재고가 부족하면 예외, 결제하지 않는다")
    void order_재고부족() {
        when(stockStore.findQuantity(1L)).thenReturn(Optional.of(2));

        assertThatThrownBy(() -> orderService.order(100L, 1L, 3, 1_000L))
                .isInstanceOf(OutOfStockException.class);
        verify(paymentGateway, never()).charge(anyLong(), anyLong());
    }
}
