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

    /**
     * POS 메뉴 이름과 비슷한 기본 메뉴 (pg_trgm, V1__init.sql). 비활성 메뉴는 뺀다.
     * 띄어쓰기를 빼고 비교한다: '카페라떼' · '카페 라떼' 는 그대로 비교하면 0.375 밖에 안 나온다.
     */
    @Query(value = """
            SELECT m.menu_id AS "menuId", m.name AS "name",
                   CAST(similarity(replace(m.name, ' ', ''), replace(:name, ' ', '')) AS double precision) AS "score"
            FROM menu m
            WHERE m.store_id = :storeId AND m.menu_type = 'MENU' AND m.sale_status <> 'INACTIVE'
              AND similarity(replace(m.name, ' ', ''), replace(:name, ' ', '')) > 0
            ORDER BY 3 DESC, m.menu_id
            LIMIT :limit
            """, nativeQuery = true)
    List<Similarity> findSimilarMenus(@Param("storeId") Long storeId, @Param("name") String name, @Param("limit") int limit);

    /** 위와 같지만 한 기본 메뉴의 옵션 중에서 찾는다 */
    @Query(value = """
            SELECT m.menu_id AS "menuId", m.name AS "name",
                   CAST(similarity(replace(m.name, ' ', ''), replace(:name, ' ', '')) AS double precision) AS "score"
            FROM menu m
            WHERE m.store_id = :storeId AND m.parent_menu_id = :parentMenuId AND m.sale_status <> 'INACTIVE'
              AND similarity(replace(m.name, ' ', ''), replace(:name, ' ', '')) > 0
            ORDER BY 3 DESC, m.menu_id
            LIMIT :limit
            """, nativeQuery = true)
    List<Similarity> findSimilarOptions(@Param("storeId") Long storeId, @Param("parentMenuId") Long parentMenuId,
                                        @Param("name") String name, @Param("limit") int limit);

    interface Similarity {
        Long getMenuId();
        String getName();
        Double getScore();
    }
}
