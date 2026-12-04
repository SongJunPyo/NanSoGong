package com.nansogong.repository;

import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface RecipeItemRepository extends JpaRepository<RecipeItem, Long> {

    /** 지금 쓰는 레시피 (아직 끝나지 않은 행) */
    List<RecipeItem> findByMenuIdAndValidToIsNull(Long menuId);

    /** 이 메뉴(또는 옵션)에 레시피 행이 한 번이라도 있었는지 (닫힌 행 포함). 첫 레시피 판단용 */
    boolean existsByMenuId(Long menuId);

    /** 여러 메뉴(예: 한 메뉴의 옵션들)의 지금 레시피를 한 번에 */
    List<RecipeItem> findByMenuIdInAndValidToIsNull(Collection<Long> menuIds);

    /** 매장 전체 메뉴의 지금 레시피 (메뉴마다 조회하지 않게 한 번에) */
    List<RecipeItem> findByStoreIdAndValidToIsNull(Long storeId);

    /** 저장 버전의 줄. 닫힌 레시피도 원래 저장 내용 그대로 조회한다. */
    List<RecipeItem> findByStoreIdAndRecipeVersionIdOrderByIdAsc(Long storeId, Long recipeVersionId);

    /** 여러 메뉴의 레시피 중 at 시각에 적용되던 행 (valid_from ≤ at < valid_to) */
    @Query("""
            select r from RecipeItem r
            where r.menuId in :menuIds
              and r.appliesTo = :appliesTo
              and r.validFrom <= :at
              and (r.validTo is null or r.validTo > :at)
            """)
    List<RecipeItem> findValidAt(@Param("menuIds") Collection<Long> menuIds,
                                 @Param("appliesTo") RecipeAppliesTo appliesTo,
                                 @Param("at") Instant at);

    /** findValidAt 과 같고 적용 주문 유형을 여러 개 받는다 (#357: ALL + 그 주문 유형 줄) */
    @Query("""
            select r from RecipeItem r
            where r.menuId in :menuIds
              and r.appliesTo in :appliesTo
              and r.validFrom <= :at
              and (r.validTo is null or r.validTo > :at)
            """)
    List<RecipeItem> findValidAtIn(@Param("menuIds") Collection<Long> menuIds,
                                   @Param("appliesTo") Collection<RecipeAppliesTo> appliesTo,
                                   @Param("at") Instant at);
}
