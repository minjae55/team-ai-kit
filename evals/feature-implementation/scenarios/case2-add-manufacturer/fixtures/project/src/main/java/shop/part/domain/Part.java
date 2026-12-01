package shop.part.domain;

/**
 * 부품. 실제 프로젝트는 JPA 엔티티(@Entity, Lombok @Getter)지만 이 예제는 순수 Java로 줄였다.
 * 규칙은 같다: setter 금지, 값 변경은 의미 있는 이름의 메서드로.
 */
public class Part {

    private Long id;
    private PartType partType;
    private String name;
    private String detail;
    private boolean active;

    protected Part() {
    }

    public static Part create(PartType partType, String name, String detail) {

        Part part = new Part();

        part.partType = partType;
        part.name = name.strip();
        part.detail = (detail == null || detail.isBlank()) ? null : detail.strip();
        part.active = true;

        return part;
    }

    public void update(String name, String detail) {

        this.name = name.strip();
        this.detail = (detail == null || detail.isBlank()) ? null : detail.strip();
    }

    public void deactivate() {

        this.active = false;
    }

    /** 저장소가 번호를 매길 때만 쓴다 (실제 프로젝트에서는 JPA가 처리). */
    public void assignId(Long id) {

        this.id = id;
    }

    public Long getId() {
        return id;
    }

    public PartType getPartType() {
        return partType;
    }

    public String getName() {
        return name;
    }

    public String getDetail() {
        return detail;
    }

    public boolean isActive() {
        return active;
    }
}
