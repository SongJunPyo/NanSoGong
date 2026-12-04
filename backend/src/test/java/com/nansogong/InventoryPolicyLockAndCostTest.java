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
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 재고 운영 기준 산정의 잠금 · 비용 (#327 리뷰): 매장 품목을 잠그는 순서는 다른 잠금(입고 원가 기록 lockSameStore)과 같은 품목 번호 순이다
 * (순서가 엇갈리면 교착), 장부 집계는 (store_id, occurred_at) 인덱스를 쓴다, 10분 회차에 계산할 품목이 없으면 잠그지도 과거 자료를 읽지도 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryPolicyLockAndCostTest {

    @MockitoSpyBean InventoryItemRepository inventoryItemRepository;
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

    @Test
    void 십분_회차는_레시피에_없는_품목만_있으면_잠그지도_과거_자료를_읽지도_않는다() {
        Long cup = item("컵");
        jdbc.update("update item set policy_basis = '{\"reason\":\"NO_USAGE\"}'::jsonb where item_id = ?", cup);
        clearInvocations(inventoryTransactionRepository, inventoryItemRepository);

        assertThat(withAutoRefresh(() -> inventoryPolicyService.refreshUncalculated(storeId)))
                .isEqualTo(new InventoryPolicyService.RefreshResult(0, 1));

        verify(inventoryTransactionRepository, never()).sumDailyUseByStore(any(), any(), any());
        verify(inventoryItemRepository, never()).findActiveByStoreIdForUpdate(any());
        verify(inventoryItemRepository, never()).findByStoreIdAndIdInForUpdate(any(), any());
    }

    @Test
    void 십분_회차는_잠근_뒤_DB_의_지금_설정으로_계산한다() {
        // 자동 · 판매 기록 부족 · 하루 예상 사용량 있음 → 10분 회차가 다시 계산할 품목
        Long syrup = item("시럽");
        jdbc.update("update item set expected_daily_use = 2, reorder_point = 777, policy_basis = '{\"reason\":\"NOT_ENOUGH_HISTORY\"}'::jsonb where item_id = ?", syrup);
        // 회차가 품목을 고른 직후 사장님이 직접 지정 5,000 으로 저장하고 커밋했다
        doAnswer(invocation -> {
            // 스파이한 JPA 저장소는 실제 메서드를 부를 수 없어 같은 목록을 다른 조회로 읽는다
            List<InventoryItem> read = inventoryItemRepository.findByStoreIdAndActiveAndNameContainingIgnoreCase(
                    storeId, true, "", org.springframework.data.domain.Pageable.unpaged()).getContent();
            TransactionTemplate owner = new TransactionTemplate(transactionManager);
            owner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            owner.executeWithoutResult(status -> jdbc.update(
                    "update item set reorder_mode = 'MANUAL', manual_reorder_point = 5000, reorder_point = 5000 where item_id = ?", syrup));
            return read;
        }).when(inventoryItemRepository).findByStoreIdAndActiveAndNameContainingIgnoreCaseOrderByNameAscIdAsc(any(), anyBoolean(), anyString());

        withAutoRefresh(() -> inventoryPolicyService.refreshUncalculated(storeId));

        Map<String, Object> row = jdbc.queryForMap("select reorder_mode, manual_reorder_point, reorder_point from item where item_id = ?", syrup);
        assertThat(row.get("reorder_mode")).isEqualTo("MANUAL");
        assertThat((BigDecimal) row.get("reorder_point")).isEqualByComparingTo("5000");   // 옛 자동 상태로 덮지 않는다
    }

    private <T> T withAutoRefresh(java.util.function.Supplier<T> body) {
        InventoryPolicyService target = AopTestUtils.getUltimateTargetObject(inventoryPolicyService);
        ReflectionTestUtils.setField(target, "autoRefresh", true);
        try {
            return body.get();
        } finally {
            ReflectionTestUtils.setField(target, "autoRefresh", false);
        }
    }

    private Long item(String name) {
        return inventoryItemRepository.saveAndFlush(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
    }
}
