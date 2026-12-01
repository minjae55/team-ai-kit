package shop.part;

import shop.part.domain.Part;
import shop.part.domain.PartType;
import shop.part.repository.PartRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 테스트용 저장소 (실제 프로젝트에서는 Testcontainers PostgreSQL) */
public class InMemoryPartRepository implements PartRepository {

    private final Map<Long, Part> store = new LinkedHashMap<>();
    private long sequence = 0;

    @Override
    public Part save(Part part) {
        if (part.getId() == null) {
            part.assignId(++sequence);
        }
        store.put(part.getId(), part);
        return part;
    }

    @Override
    public Optional<Part> findById(Long id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public List<Part> findAllByOrderByPartTypeAscNameAsc() {
        List<Part> parts = new ArrayList<>(store.values());
        parts.sort(Comparator.comparing(Part::getPartType).thenComparing(Part::getName));
        return parts;
    }

    @Override
    public boolean existsByPartTypeAndName(PartType partType, String name) {
        return store.values().stream()
                .anyMatch(p -> p.getPartType() == partType && p.getName().equals(name));
    }

    @Override
    public boolean existsByPartTypeAndNameAndIdNot(PartType partType, String name, Long id) {
        return store.values().stream()
                .anyMatch(p -> p.getPartType() == partType && p.getName().equals(name) && !p.getId().equals(id));
    }
}
