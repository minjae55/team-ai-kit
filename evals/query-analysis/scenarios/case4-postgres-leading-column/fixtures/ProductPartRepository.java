package io.github.example.pcshop.product.repository;

import io.github.example.pcshop.product.entity.ProductPart;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ProductPartRepository extends JpaRepository<ProductPart, Long> {

    // 관리자: 부품을 단종(비활성화)하기 전에 "이 부품을 쓰는 상품 구성" 목록을 보여 준다
    List<ProductPart> findByPartId(Long partId);
}
