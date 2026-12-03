package com.nansogong;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryPolicyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 재고 운영 기준 산정의 잠금 · 비용 (#327 리뷰): 매장 품목을 잠그는 순서는 다른 잠금(입고 원가 기록 lockSameStore)과 같은 품목 번호 순이다
 * (순서가 엇갈리면 교착), 장부 집계는 (store_id, occurred_at) 인덱스를 쓴다, 10분 회차에 계산할 품목이 없으면 잠그지도 과거 자료를 읽지도 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryPolicyLockAndCostTest {

    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryPolicyService inventoryPolicyService;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean InventoryTransactionRepository inventoryTransactionRepository;

    Long storeId;

    @BeforeEach
    void setUp() {
        Long memberId = memberRepository.save(Member.create("l" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d3".formatted(memberId), "잠금카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    @Test
    void 매장_품목은_품목_번호_순서로_잠근다() {
        Long first = item("다시마");   // 번호는 먼저, 이름은 뒤
        Long second = item("가루");

        List<Long> locked = new TransactionTemplate(transactionManager).execute(status ->
                inventoryItemRepository.findActiveByStoreIdForUpdate(storeId).stream().map(InventoryItem::getId).toList());

        assertThat(locked).containsExactly(first, second);
    }

    @Test
    void 장부에_매장_발생_시각_인덱스가_있다() {
        Integer found = jdbc.queryForObject("""
                SELECT count(*) FROM pg_indexes WHERE tablename = 'inventory_transaction'
                  AND indexdef LIKE '%(store_id, occurred_at)%'
                """, Integer.class);

        assertThat(found).isEqualTo(1);
    }

    @Test
    void 십분_회차에_계산할_품목이_없으면_과거_자료를_읽지_않는다() {
        Long milk = item("우유");
        InventoryItem calculated = inventoryItemRepository.findById(milk).orElseThrow();
        calculated.applyPolicy(new BigDecimal("1000"), null, Map.of("method", "FORECAST_ERROR", "autoReorderPoint", 1000));
        inventoryItemRepository.saveAndFlush(calculated);
        clearInvocations(inventoryTransactionRepository);

        InventoryPolicyService target = AopTestUtils.getUltimateTargetObject(inventoryPolicyService);
        ReflectionTestUtils.setField(target, "autoRefresh", true);
        try {
            assertThat(inventoryPolicyService.refreshUncalculated(storeId)).isEqualTo(new InventoryPolicyService.RefreshResult(1, 0));
        } finally {
            ReflectionTestUtils.setField(target, "autoRefresh", false);
        }

        verify(inventoryTransactionRepository, never()).sumDailyUseByStore(any(), any(), any());
    }

    private Long item(String name) {
        return inventoryItemRepository.saveAndFlush(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
    }
}
