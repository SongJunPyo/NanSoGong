package com.nansogong.repository;

import com.nansogong.model.Menu;
import com.nansogong.model.MenuType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MenuRepository extends JpaRepository<Menu, Long> {

    /** 매장의 기본 메뉴 목록 또는 옵션 목록 (번호 순) */
    List<Menu> findByStoreIdAndMenuTypeOrderByIdAsc(Long storeId, MenuType menuType);

    /**
     * 매장의 운영 중인 기본 메뉴 (메뉴 번호 순, #274): 옵션 · 삭제 · 판매 중지(INACTIVE) 는 빼고 품절(SOLD_OUT) 은 넣는다 (Menu.isOperating).
     * 재고 운영 기준(RecipeService.baseUsageByMenu) · 수요예측 대상(MenuService.forecastMenus) 이 같은 범위를 쓰도록 한 곳에 둔다
     */
    default List<Menu> findOperatingBaseMenus(Long storeId) {
        return findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU).stream().filter(Menu::isOperating).toList();
    }

    /** 기본 메뉴에 붙은 옵션 목록 */
    List<Menu> findByParentMenuIdOrderByIdAsc(Long parentMenuId);

    /** 이 매장의 메뉴 하나 (다른 매장 메뉴면 비어 있음) */
    Optional<Menu> findByIdAndStoreId(Long menuId, Long storeId);

    /**
     * 위와 같지만 메뉴 행을 잠근다 (SELECT ... FOR UPDATE).
     * 같은 메뉴 레시피를 동시에 저장하면 뒤에 온 쪽은 앞의 저장이 끝날 때까지 기다린다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Menu m where m.id = :menuId and m.storeId = :storeId")
    Optional<Menu> findByIdAndStoreIdForUpdate(@Param("menuId") Long menuId, @Param("storeId") Long storeId);

    /** 이 매장의 메뉴들 (다른 매장 메뉴 번호는 빠진다) */
    List<Menu> findByStoreIdAndIdIn(Long storeId, Collection<Long> menuIds);

    /** 삭제하지 않은 기본 메뉴가 있는 매장 번호 (메뉴 개선 정기 자동 추천 #193, 번호 순) */
    @Query("select distinct m.storeId from Menu m where m.menuType = :type and m.deletedAt is null order by m.storeId")
    List<Long> findStoreIdsWithMenus(@Param("type") MenuType type);

    /**
     * POS 메뉴 이름과 비슷한 메뉴를 이름 여러 개에 대해 한 번에 찾는다 (pg_trgm, V1__init.sql). 비활성 · 삭제된 메뉴는 뺀다.
     * queries 는 [{"parentMenuId": null 또는 번호, "name": "..."}] JSON 이다 (배열 파라미터 대신 문자열 하나로 넘긴다).
     * parentMenuId 가 null 이면 기본 메뉴 중에서, 있으면 그 메뉴의 옵션 중에서 이름마다 상위 limit 개.
     * 띄어쓰기를 빼고 비교한다: '카페라떼' · '카페 라떼' 는 그대로 비교하면 0.375 밖에 안 나온다.
     *
     * @return ord 는 queries 안의 순서 (1부터). 후보가 없는 이름은 행이 없다
     */
    @Query(value = """
            SELECT CAST(q.ord AS integer) AS "ord", c.menu_id AS "menuId", c.name AS "name", c.score AS "score"
            FROM jsonb_array_elements(CAST(:queries AS jsonb)) WITH ORDINALITY AS q(item, ord)
            CROSS JOIN LATERAL (
                SELECT m.menu_id, m.name,
                       CAST(similarity(replace(m.name, ' ', ''), replace(q.item ->> 'name', ' ', '')) AS double precision) AS score
                FROM menu m
                WHERE m.store_id = :storeId AND m.sale_status <> 'INACTIVE' AND m.deleted_at IS NULL
                  AND CASE WHEN q.item ->> 'parentMenuId' IS NULL THEN m.menu_type = 'MENU'
                           ELSE m.parent_menu_id = CAST(q.item ->> 'parentMenuId' AS bigint) END
                  AND similarity(replace(m.name, ' ', ''), replace(q.item ->> 'name', ' ', '')) > 0
                ORDER BY 3 DESC, m.menu_id
                LIMIT :limit
            ) c
            ORDER BY 1, 4 DESC, 2
            """, nativeQuery = true)
    List<Similarity> findSimilarMenus(@Param("storeId") Long storeId, @Param("queries") String queriesJson, @Param("limit") int limit);

    interface Similarity {
        Integer getOrd();
        Long getMenuId();
        String getName();
        Double getScore();
    }
}
