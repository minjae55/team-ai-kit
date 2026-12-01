package shop.part.dto;

import shop.part.domain.Part;
import shop.part.domain.PartType;

public record PartResponse(
        Long id,
        PartType partType,
        String name,
        String detail,
        boolean isActive
) {

    public static PartResponse from(Part part) {

        return new PartResponse(
                part.getId(),
                part.getPartType(),
                part.getName(),
                part.getDetail(),
                part.isActive()
        );
    }
}
