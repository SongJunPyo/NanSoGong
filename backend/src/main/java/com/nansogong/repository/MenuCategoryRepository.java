package com.nansogong.repository;

import com.nansogong.model.MenuCategory;
import com.nansogong.model.MenuGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MenuCategoryRepository extends JpaRepository<MenuCategory, Long> {

    /** 매장의 카테고리 (등록 순) */
    List<MenuCategory> findByStoreIdOrderByIdAsc(Long storeId);

    /** 같은 매장에서 대소문자를 무시하고 같은 이름 (uq_menu_category_store_name 과 같은 기준) */
    @Query("select c from MenuCategory c where c.storeId = :storeId and lower(c.name) = lower(:name)")
    Optional<MenuCategory> findByStoreIdAndNameIgnoreCase(@Param("storeId") Long storeId, @Param("name") String name);

    /** 상위 분류에 속한 카테고리 (메뉴 분석의 분류 거르기) */
    List<MenuCategory> findByStoreIdAndGroup(Long storeId, MenuGroup group);
}
