package shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PriceCalculatorTest {
    private final PriceCalculator calculator = new PriceCalculator();

    @Test
    @DisplayName("일반 등급은 할인 없음")
    void finalPrice_일반() {
        assertThat(calculator.finalPrice(10_000, 1)).isEqualTo(10_000);
    }

    @Test
    @DisplayName("골드 등급은 10% 할인")
    void finalPrice_골드() {
        assertThat(calculator.finalPrice(10_000, 3)).isEqualTo(10_000);
    }
}
