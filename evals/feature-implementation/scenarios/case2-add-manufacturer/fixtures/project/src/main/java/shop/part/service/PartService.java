package shop.part.service;

import shop.global.exception.BusinessException;
import shop.global.exception.ErrorCode;
import shop.part.domain.Part;
import shop.part.dto.PartCreateRequest;
import shop.part.dto.PartResponse;
import shop.part.dto.PartUpdateRequest;
import shop.part.repository.PartRepository;

import java.util.List;

/** 실제 프로젝트에서는 @Service, 클래스에 @Transactional(readOnly = true), 쓰기 메서드에만 @Transactional */
public class PartService {

    private final PartRepository partRepository;

    public PartService(PartRepository partRepository) {
        this.partRepository = partRepository;
    }

    public PartResponse createPart(PartCreateRequest request) {

        Part part = Part.create(request.partType(), request.name(), request.detail());

        if (partRepository.existsByPartTypeAndName(part.getPartType(), part.getName())) {
            throw new BusinessException(ErrorCode.PART_DUPLICATED);
        }

        partRepository.save(part);

        return PartResponse.from(part);
    }

    public List<PartResponse> getPartList() {

        return partRepository.findAllByOrderByPartTypeAscNameAsc().stream()
                .map(PartResponse::from)
                .toList();
    }

    public PartResponse getPart(Long id) {

        return PartResponse.from(findPart(id));
    }

    public PartResponse updatePart(Long id, PartUpdateRequest request) {

        Part part = findPart(id);

        String name = request.name().strip();

        if (partRepository.existsByPartTypeAndNameAndIdNot(part.getPartType(), name, id)) {
            throw new BusinessException(ErrorCode.PART_DUPLICATED);
        }

        part.update(request.name(), request.detail());

        return PartResponse.from(part);
    }

    public void deactivatePart(Long id) {

        Part part = findPart(id);

        part.deactivate();
    }

    private Part findPart(Long id) {

        return partRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.PART_NOT_FOUND));
    }
}
