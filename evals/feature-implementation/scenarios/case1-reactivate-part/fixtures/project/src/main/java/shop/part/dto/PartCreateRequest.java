package shop.part.dto;

import shop.part.domain.PartType;

/** 실제 프로젝트에서는 @NotNull partType, @NotBlank @Size(max = 100) name, @Size(max = 255) detail */
public record PartCreateRequest(
        PartType partType,
        String name,
        String detail
) {
}
