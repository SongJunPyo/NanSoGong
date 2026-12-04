package com.nansogong.repository;

import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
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

    /** 완료일 기록 트랜잭션에만 잠금 대기 3초를 적용한다. 커밋·롤백 뒤에는 커넥션에 남지 않는다 */
    @Query(value = "select set_config('lock_timeout', '3s', true)", nativeQuery = true)
    String useSalesCompletionLockTimeout();

    /** 수집 완료일을 기록할 연동. 늦게 끝난 수집이 앞선 완료일을 덮지 않도록 같은 행의 기록을 직렬화한다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Integration i where i.id = :integrationId and i.storeId = :storeId")
    Optional<Integration> findByIdAndStoreIdForUpdate(@Param("integrationId") Long integrationId,
                                                    @Param("storeId") Long storeId);

    /**
     * 한 종류 · 외부 매장 ID 의 연동 (UNIQUE (provider, external_store_id) 라 많아야 하나, 해제한 것 포함).
     * 토스 POS 연결(#351)이 같은 가맹점을 동시에 연결하지 못하게 행을 잠근다
     */
    Optional<Integration> findByProviderAndExternalStoreId(IntegrationProvider provider, String externalStoreId);

    /** 토스 POS 플러그인 키(SHA-256 16진수)로 연동 하나 (#393). 키는 연동마다 달라 많아야 하나다 */
    Optional<Integration> findByPluginKeyHash(String pluginKeyHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Integration i where i.provider = :provider and i.externalStoreId = :externalStoreId")
    Optional<Integration> findByProviderAndExternalStoreIdForUpdate(@Param("provider") IntegrationProvider provider,
                                                                   @Param("externalStoreId") String externalStoreId);

    /** 매장의 한 종류 연동들 (번호 순). 예: 금융(OPEN_BANKING) 연동 상태 */
    List<Integration> findByStoreIdAndProviderOrderByIdAsc(Long storeId, IntegrationProvider provider);

    /** 매장의 모든 연동 (번호 순, 화면의 연동 목록) */
    List<Integration> findByStoreIdOrderByIdAsc(Long storeId);

    /** 모든 매장의 한 종류 연동 중 상태가 status 가 아닌 것 (번호 순). 예: 해제하지 않은 POS 연동 (POS 메뉴 자동 불러오기 #312) */
    List<Integration> findByProviderAndStatusNotOrderByIdAsc(IntegrationProvider provider, IntegrationStatus status);
}
