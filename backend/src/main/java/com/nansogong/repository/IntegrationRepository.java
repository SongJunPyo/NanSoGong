package com.nansogong.repository;

import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface IntegrationRepository extends JpaRepository<Integration, Long> {

    /** 매장의 연동 목록 (GET /integrations) */
    List<Integration> findByStoreId(Long storeId);

    /** 이 매장의 연동 하나 (다른 매장 연동이면 비어 있음) */
    Optional<Integration> findByIdAndStoreId(Long integrationId, Long storeId);

    /** 수집 완료일을 기록할 연동. 늦게 끝난 수집이 앞선 완료일을 덮지 않도록 같은 행의 기록을 직렬화한다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Integration i where i.id = :integrationId and i.storeId = :storeId")
    Optional<Integration> findByIdAndStoreIdForUpdate(@Param("integrationId") Long integrationId,
                                                    @Param("storeId") Long storeId);

    /** 매장의 한 종류 연동들 (번호 순). 예: 금융(OPEN_BANKING) 연동 상태 */
    List<Integration> findByStoreIdAndProviderOrderByIdAsc(Long storeId, IntegrationProvider provider);

    /** 매장의 모든 연동 (번호 순, 화면의 연동 목록) */
    List<Integration> findByStoreIdOrderByIdAsc(Long storeId);
}
