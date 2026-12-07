package com.nansogong.repository;

import com.nansogong.model.InventoryItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InventoryItemRepository extends JpaRepository<InventoryItem, Long> {

    /** 매장의 품목 하나. 다른 매장 품목이면 비어 있다 */
    Optional<InventoryItem> findByIdAndStoreId(Long itemId, Long storeId);

    /**
     * 매장의 품목 하나를 잠그고 가져온다 (SELECT … FOR UPDATE). 트랜잭션이 끝날 때까지 같은 품목을 잠그려는 요청은 기다린다.
     * 초기 재고처럼 "품목당 한 번" 인 기록을 동시에 두 번 저장하지 않으려고 쓴다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from InventoryItem i where i.id = :itemId and i.storeId = :storeId")
    Optional<InventoryItem> findByIdAndStoreIdForUpdate(@Param("itemId") Long itemId, @Param("storeId") Long storeId);

    /** 매장의 품목 중 ids 에 든 것만. 없거나 다른 매장 품목은 결과에서 빠진다 */
    List<InventoryItem> findByStoreIdAndIdIn(Long storeId, Collection<Long> ids);

    /** 위와 같지만 행을 잠근다 (SELECT ... FOR UPDATE). 교착을 피하려고 id 순으로 잠근다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from InventoryItem i where i.storeId = :storeId and i.id in :ids order by i.id")
    List<InventoryItem> findByStoreIdAndIdInForUpdate(@Param("storeId") Long storeId, @Param("ids") Collection<Long> ids);

    /** 품목이 하나라도 있는 매장 번호들 (재고 부족 알림 작업이 돌 매장) */
    @Query("select distinct i.storeId from InventoryItem i order by i.storeId")
    List<Long> findStoreIdsWithItems();

    /** 재고 현황용: 매장의 품목 전체 (이름 검색, 이름 순). 상태 필터를 계산 뒤에 걸어야 해서 페이지로 자르지 않는다 */
    List<InventoryItem> findByStoreIdAndNameContainingIgnoreCaseOrderByNameAscIdAsc(Long storeId, String name);

    /** 재고 현황용: 매장의 품목 전체 (이름 검색 + 사용 여부, 이름 순) */
    List<InventoryItem> findByStoreIdAndActiveAndNameContainingIgnoreCaseOrderByNameAscIdAsc(Long storeId, boolean active, String name);

    /**
     * 매장의 사용 중 품목을 잠그고 읽는다 (품목 번호 순). 매일 운영 기준 산정이 쓴다 (#327):
     * 산정 중에 사장님이 부족 기준 설정을 바꿔도 산정이 옛 모드로 최종 기준을 덮어쓰지 않게 한다.
     * 🚨 다른 여러 품목 잠금(findByStoreIdAndIdInForUpdate, 입고 원가 기록)과 같은 번호 순서로 잠근다 (순서가 엇갈리면 교착)
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from InventoryItem i where i.storeId = :storeId and i.active = true order by i.id")
    List<InventoryItem> findActiveByStoreIdForUpdate(@Param("storeId") Long storeId);

    /** 매장의 품목 목록 (이름 검색). name 이 "" 이면 전체 */
    Page<InventoryItem> findByStoreIdAndNameContainingIgnoreCase(Long storeId, String name, Pageable pageable);

    /** 매장의 품목 목록 (이름 검색 + 사용 여부) */
    Page<InventoryItem> findByStoreIdAndActiveAndNameContainingIgnoreCase(Long storeId, boolean active, String name, Pageable pageable);

    /** 같은 매장에 같은 이름의 사용 중 품목이 있는지 (등록할 때) */
    boolean existsByStoreIdAndNameAndActiveTrue(Long storeId, String name);

    /** 같은 매장에 같은 이름의 사용 중 품목이 자기 말고 있는지 (수정할 때) */
    boolean existsByStoreIdAndNameAndActiveTrueAndIdNot(Long storeId, String name, Long itemId);

    /** 그 거래처를 주 거래처로 둔 품목 수 (사용 중지 품목 포함, 거래처 삭제 확인 #567) */
    long countByStoreIdAndDefaultSupplierId(Long storeId, Long defaultSupplierId);
}
