package shop.part.repository;

import shop.part.domain.Part;
import shop.part.domain.PartType;

import java.util.List;
import java.util.Optional;

/** 실제 프로젝트에서는 JpaRepository<Part, Long> */
public interface PartRepository {

    Part save(Part part);

    Optional<Part> findById(Long id);

    List<Part> findAllByOrderByPartTypeAscNameAsc();

    boolean existsByPartTypeAndName(PartType partType, String name);

    boolean existsByPartTypeAndNameAndIdNot(PartType partType, String name, Long id);
}
