package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 거래처 배송 기간 계약 메서드 leadTimeDaysOf (#118 Step 1) */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class PurchaseSupplierLeadTimeTest {

    @Autowired PurchaseSupplierService purchaseSupplierService;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    Long storeId, otherStoreId;

    @BeforeEach
    void setUp() {
        Long memberId = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "거래처카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        otherStoreId = storeRepository.save(Store.create(memberId, "%09d2".formatted(memberId), "다른카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    /** 거래처 하나. 배송 기간은 DB 에 직접 넣는다: 등록 API 검증(0 이상)을 거치지 않은 잘못된 값(음수)도 넣어 보려고 */
    private Long supplier(Long store, String name, Integer leadTimeDays) {
        Long id = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.manual(store, name)).getId();
        jdbc.update("update supplier set lead_time_days = ? where supplier_id = ?", leadTimeDays, id);
        return id;
    }

    @Test
    void 배송_기간이_있는_거래처만_그_값을_준다() {
        Long milk = supplier(storeId, "○○유통", 2);
        Long sameDay = supplier(storeId, "동네마트", 0);           // 당일 도착도 값이다
        Long unknown = supplier(storeId, "모르는유통", null);       // 모르면 빠진다 (0일이 아니다)
        Long broken = supplier(storeId, "잘못된값", -1);            // 음수는 잘못 들어간 값이라 빠진다
        Long others = supplier(otherStoreId, "남의유통", 1);        // 다른 매장 거래처는 빠진다
        entityManager.clear();

        Map<Long, Integer> leadTimes = purchaseSupplierService.leadTimeDaysOf(storeId,
                List.of(milk, sameDay, unknown, broken, others, 999_999_999L));

        assertThat(leadTimes).containsOnlyKeys(milk, sameDay);
        assertThat(leadTimes.get(milk)).isEqualTo(2);
        assertThat(leadTimes.get(sameDay)).isZero();
    }

    @Test
    void 빈_목록이면_빈_맵() {
        assertThat(purchaseSupplierService.leadTimeDaysOf(storeId, List.of())).isEmpty();
    }

    @Test
    void 거래처를_저장해도_배송_기간은_지우지_않는다() {
        Long id = supplier(storeId, "○○유통", 2);
        entityManager.clear();

        // 직접 발주가 같은 이름 거래처를 다시 저장하는 경우처럼 엔티티로 다시 저장해도 배송 기간은 그대로
        purchaseSupplierRepository.saveAndFlush(purchaseSupplierRepository.findById(id).orElseThrow());
        entityManager.clear();

        assertThat(jdbc.queryForObject("select lead_time_days from supplier where supplier_id = ?", Integer.class, id)).isEqualTo(2);
    }
}
