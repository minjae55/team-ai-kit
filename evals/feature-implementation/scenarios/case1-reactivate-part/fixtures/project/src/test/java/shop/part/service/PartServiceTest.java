package shop.part.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import shop.global.exception.BusinessException;
import shop.global.exception.ErrorCode;
import shop.part.InMemoryPartRepository;
import shop.part.domain.PartType;
import shop.part.dto.PartCreateRequest;
import shop.part.dto.PartResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartServiceTest {

    private PartService partService;

    @BeforeEach
    void setUp() {
        partService = new PartService(new InMemoryPartRepository());
    }

    @Test
    @DisplayName("부품을 등록하면 이름 앞뒤 공백이 제거되고 사용 중 상태가 된다")
    void 부품_등록() {
        PartResponse response = partService.createPart(new PartCreateRequest(PartType.GPU, "  RTX 4060 ", null));

        assertThat(response.name()).isEqualTo("RTX 4060");
        assertThat(response.isActive()).isTrue();
    }

    @Test
    @DisplayName("같은 종류에 같은 이름의 부품은 등록할 수 없다")
    void 부품_중복_등록() {
        partService.createPart(new PartCreateRequest(PartType.GPU, "RTX 4060", null));

        assertThatThrownBy(() -> partService.createPart(new PartCreateRequest(PartType.GPU, "RTX 4060", null)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.PART_DUPLICATED);
    }

    @Test
    @DisplayName("부품을 비활성화하면 사용 중이 아니게 된다")
    void 부품_비활성화() {
        Long id = partService.createPart(new PartCreateRequest(PartType.CPU, "Ryzen 5 7600", null)).id();

        partService.deactivatePart(id);

        assertThat(partService.getPart(id).isActive()).isFalse();
    }

    @Test
    @DisplayName("없는 부품을 비활성화하면 PART_NOT_FOUND")
    void 없는_부품_비활성화() {
        assertThatThrownBy(() -> partService.deactivatePart(999L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.PART_NOT_FOUND);
    }
}
