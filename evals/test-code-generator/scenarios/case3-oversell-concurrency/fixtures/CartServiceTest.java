package shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CartServiceTest {

    @Mock
    CartRepository cartRepository;

    @InjectMocks
    CartService cartService;

    @Test
    @DisplayName("이미 담긴 상품이면 수량을 더한다")
    void add_이미담긴상품_수량합산() {
        when(cartRepository.findQuantity(1L, 10L)).thenReturn(Optional.of(2));

        cartService.add(1L, 10L, 3);

        verify(cartRepository).save(1L, 10L, 5);
    }

    @Test
    @DisplayName("수량이 0이면 예외")
    void add_수량0_예외() {
        assertThatThrownBy(() -> cartService.add(1L, 10L, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
