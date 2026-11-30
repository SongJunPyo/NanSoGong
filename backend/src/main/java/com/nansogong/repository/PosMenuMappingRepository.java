package com.nansogong.repository;

import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.PosMenuMapping;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PosMenuMappingRepository extends JpaRepository<PosMenuMapping, Long> {

    /** 한 POS 연동에서 메뉴 · 옵션 코드 하나로 연결 찾기 (UNIQUE 라 하나뿐). 기본 메뉴는 posOptionCode = "" */
    Optional<PosMenuMapping> findByIntegrationIdAndPosMenuCodeAndPosOptionCode(Long integrationId, String posMenuCode, String posOptionCode);

    /** 매장의 연결 상태별 행 (메뉴 목록의 'POS 연결됨' 표시) */
    List<PosMenuMapping> findByStoreIdAndStatus(Long storeId, PosMappingStatus status);

    /**
     * 한 POS 연동 · 한 메뉴 코드의 기본 메뉴("") · 옵션 코드들 연결을 한 번에 (MenuService.resolve).
     * 연동이 둘이면 같은 코드가 연동마다 있을 수 있어서 연동 기준으로 찾고, 다른 매장 연결을 읽지 않게 매장도 함께 건다
     */
    List<PosMenuMapping> findByStoreIdAndIntegrationIdAndPosMenuCodeAndPosOptionCodeIn(
            Long storeId, Long integrationId, String posMenuCode, Collection<String> posOptionCodes);

    // ---- POS 메뉴 연결 화면 (#94, GET /integrations/{integrationId}/pos-menu-mappings) ----

    /**
     * POS 메뉴 불러오기: 없는 코드만 미연결로 추가한다. 이미 있으면 건드리지 않는다.
     * UNIQUE (integration_id, pos_menu_code, pos_option_code) 로 동시에 불러와도 한 번만 생긴다.
     *
     * @return 새로 추가한 행 수 (0 또는 1)
     */
    @Modifying
    @Query(value = """
            INSERT INTO pos_menu_mapping (store_id, integration_id, pos_menu_code, pos_option_code, pos_name, status)
            VALUES (:storeId, :integrationId, :posMenuCode, :posOptionCode, :posName, 'UNMAPPED')
            ON CONFLICT (integration_id, pos_menu_code, pos_option_code) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("storeId") Long storeId, @Param("integrationId") Long integrationId,
                       @Param("posMenuCode") String posMenuCode, @Param("posOptionCode") String posOptionCode,
                       @Param("posName") String posName);

    /** 한 연동의 연결 전부 (불러오기에서 이름 비교). 같은 순서로 고쳐서 동시에 불러와도 서로 기다리다 막히지 않게 한다 */
    List<PosMenuMapping> findByIntegrationId(Long integrationId, Sort sort);

    /** 한 연동의 연결 목록 (정렬은 부르는 쪽 Pageable) */
    Page<PosMenuMapping> findByIntegrationId(Long integrationId, Pageable pageable);

    Page<PosMenuMapping> findByIntegrationIdAndStatus(Long integrationId, PosMappingStatus status, Pageable pageable);

    /** 여러 POS 메뉴 코드의 기본 메뉴 행 (옵션 행 옆에 POS 메뉴 이름 · 연결된 앱 메뉴를 붙일 때) */
    List<PosMenuMapping> findByIntegrationIdAndPosOptionCodeAndPosMenuCodeIn(
            Long integrationId, String posOptionCode, Collection<String> posMenuCodes);

    /** 한 POS 메뉴 코드의 옵션 행들 (기본 메뉴 연결이 바뀌면 옵션 연결을 되돌린다) */
    List<PosMenuMapping> findByIntegrationIdAndPosMenuCodeAndPosOptionCodeNot(
            Long integrationId, String posMenuCode, String posOptionCode);

    /** 상태별 개수 (화면의 '미연결 N') */
    @Query("select m.status as status, count(m) as count from PosMenuMapping m where m.integrationId = :integrationId group by m.status")
    List<StatusCount> countByStatus(@Param("integrationId") Long integrationId);

    /** 연결 행의 POS 메뉴 코드만 (엔티티를 잠그기 전에 읽지 않으려고 값만 꺼낸다) */
    @Query("select m.posMenuCode from PosMenuMapping m where m.id = :id and m.integrationId = :integrationId")
    Optional<String> findPosMenuCode(@Param("id") Long id, @Param("integrationId") Long integrationId);

    /**
     * 연결 행 하나를 잠근다 (SELECT ... FOR UPDATE). 연결을 바꿀 때는 기본 메뉴 행 → 옵션 행 순서로 잠근다:
     * 기본 메뉴 연결을 바꾸는 동안 옵션이 옛 메뉴의 옵션에 연결되지 않게 한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from PosMenuMapping m where m.integrationId = :integrationId and m.posMenuCode = :posMenuCode and m.posOptionCode = :posOptionCode")
    Optional<PosMenuMapping> findForUpdate(@Param("integrationId") Long integrationId, @Param("posMenuCode") String posMenuCode,
                                           @Param("posOptionCode") String posOptionCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from PosMenuMapping m where m.id = :id and m.integrationId = :integrationId")
    Optional<PosMenuMapping> findByIdForUpdate(@Param("id") Long id, @Param("integrationId") Long integrationId);

    interface StatusCount {
        PosMappingStatus getStatus();
        long getCount();
    }

    /**
     * 지금 기본 메뉴 연결 (#99, 수요예측 · 메뉴별 집계용): 옵션 코드가 빈 행 · MAPPED · 연결된 메뉴가 이 매장의 기본 메뉴.
     * 연결 안 됨 · 제외 · 옵션 연결은 나오지 않는다
     */
    @Query("select m.posMenuCode as posMenuCode, m.menuId as menuId from PosMenuMapping m, Menu menu"
            + " where m.storeId = :storeId and m.integrationId = :integrationId and m.posOptionCode = ''"
            + " and m.status = com.nansogong.model.PosMappingStatus.MAPPED and m.posMenuCode in :codes"
            + " and menu.id = m.menuId and menu.storeId = :storeId and menu.menuType = com.nansogong.model.MenuType.MENU")
    List<BaseMenuCode> findMappedBaseMenus(@Param("storeId") Long storeId, @Param("integrationId") Long integrationId,
                                          @Param("codes") Collection<String> posMenuCodes);

    interface BaseMenuCode {
        String getPosMenuCode();
        Long getMenuId();
    }
}
