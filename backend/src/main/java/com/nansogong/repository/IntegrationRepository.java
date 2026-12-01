package com.nansogong.repository;

import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface IntegrationRepository extends JpaRepository<Integration, Long> {

    /** 매장의 연동 목록 (GET /integrations) */
    List<Integration> findByStoreId(Long storeId);

    /** 이 매장의 연동 하나 (다른 매장 연동이면 비어 있음) */
    Optional<Integration> findByIdAndStoreId(Long integrationId, Long storeId);

    /** 매장의 한 종류 연동들 (번호 순). 예: 금융(OPEN_BANKING) 연동 상태 */
    List<Integration> findByStoreIdAndProviderOrderByIdAsc(Long storeId, IntegrationProvider provider);

    /** 매장의 모든 연동 (번호 순, 화면의 연동 목록) */
    List<Integration> findByStoreIdOrderByIdAsc(Long storeId);
}
