package com.nansogong.repository;

import com.nansogong.model.PurchaseSupplier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PurchaseSupplierRepository extends JpaRepository<PurchaseSupplier, Long> {

    /** 매장의 거래처 하나. 다른 매장 거래처면 비어 있다 */
    Optional<PurchaseSupplier> findByIdAndStoreId(Long supplierId, Long storeId);

    /** 이름으로 찾기 (직접 발주에서 이름만 받았을 때). 같은 이름이 여럿이면 먼저 만든 것 */
    Optional<PurchaseSupplier> findFirstByStoreIdAndNameOrderByIdAsc(Long storeId, String name);

    /** 목록 응답에 거래처 이름을 붙일 때 */
    List<PurchaseSupplier> findByStoreIdAndIdIn(Long storeId, Collection<Long> ids);
}
