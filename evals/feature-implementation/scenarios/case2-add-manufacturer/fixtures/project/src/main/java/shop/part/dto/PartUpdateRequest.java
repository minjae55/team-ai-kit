package shop.part.dto;

/** 실제 프로젝트에서는 @NotBlank @Size(max = 100) name, @Size(max = 255) detail */
public record PartUpdateRequest(
        String name,
        String detail
) {
}
