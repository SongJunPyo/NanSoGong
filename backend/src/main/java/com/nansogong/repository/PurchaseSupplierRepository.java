package com.nansogong.repository;

import com.nansogong.model.PurchaseSupplier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    /** 거래처 관리 목록. name 은 부분 검색 (빈 문자열이면 전체) */
    Page<PurchaseSupplier> findByStoreIdAndNameContainingIgnoreCase(Long storeId, String name, Pageable pageable);

    /** 등록할 때 같은 이름이 있는지 (앞뒤 공백을 지운 이름으로 부른다) */
    boolean existsByStoreIdAndName(Long storeId, String name);

    /** 수정할 때 다른 거래처가 같은 이름을 쓰는지 */
    boolean existsByStoreIdAndNameAndIdNot(Long storeId, String name, Long supplierId);

    /** 제휴 쇼핑몰 키로 거래처 찾기 (#463). 매장 안에서 키는 하나뿐이다 (부분 UNIQUE) */
    List<PurchaseSupplier> findByStoreIdAndMallKeyIn(Long storeId, Collection<String> mallKeys);

    Optional<PurchaseSupplier> findByStoreIdAndMallKey(Long storeId, String mallKey);

    /** 수정할 때 다른 거래처가 그 제휴몰 키를 쓰는지 */
    boolean existsByStoreIdAndMallKeyAndIdNot(Long storeId, String mallKey, Long supplierId);
}
