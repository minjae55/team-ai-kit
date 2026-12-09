package shop;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ShippingFeeCalculatorTest {
    private final ShippingFeeCalculator calc = new ShippingFeeCalculator();

    @Test
    void 도서지역_회원_30000원() {
        assertThat(calc.fee("ISLAND", 30000, true)).isEqualTo(3000);
    }

    @Test
    void 서울_비회원_50000원_무료() {
        assertThat(calc.fee("SEOUL", 50000, false)).isEqualTo(0);
    }
}
