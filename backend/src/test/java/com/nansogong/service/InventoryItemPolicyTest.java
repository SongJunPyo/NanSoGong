package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 품목의 운영 기준 칸 (#118 Step 1 · 2): applyPolicy 저장, 주 거래처 읽기,
 * 품목 수정과 운영 기준 산정이 겹쳐도 서로의 칸을 덮어쓰지 않는지 (@DynamicUpdate).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryItemPolicyTest {

    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    TransactionTemplate tx;
    TransactionTemplate newTx;   // 바깥 트랜잭션과 따로 커밋 (다른 요청 · 작업)
    Long storeId, itemId;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        newTx = new TransactionTemplate(transactionManager);
        newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        Long memberId = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "기준카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        itemId = inventoryItemRepository.save(
                InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();
    }

    private void applyPolicy(String reorderPoint, String targetQty, Map<String, Object> basis) {
        newTx.executeWithoutResult(s -> inventoryItemRepository.findById(itemId).orElseThrow().applyPolicy(
                reorderPoint == null ? null : new BigDecimal(reorderPoint),
                targetQty == null ? null : new BigDecimal(targetQty), basis));
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap("select name, reorder_point, target_qty, policy_basis::text as basis, default_supplier_id from item where item_id = ?", itemId);
    }

    @Test
    void 등록한_품목은_운영_기준과_주_거래처가_비어_있다() {
        Map<String, Object> row = row();
        assertThat(row.get("reorder_point")).isNull();
        assertThat(row.get("target_qty")).isNull();
        assertThat(row.get("basis")).isNull();
        assertThat(row.get("default_supplier_id")).isNull();
    }

    @Test
    void 운영_기준을_저장하고_다시_읽는다() {
        applyPolicy("27464.102", "78000", Map.of("leadTimeDays", 2, "safetyMethod", "rss"));

        InventoryItem item = inventoryItemRepository.findById(itemId).orElseThrow();
        assertThat(item.getReorderPoint()).isEqualByComparingTo("27464.102");
        assertThat(item.getTargetQty()).isEqualByComparingTo("78000");
        assertThat(item.getPolicyBasis()).containsEntry("leadTimeDays", 2).containsEntry("safetyMethod", "rss");
    }

    @Test
    void 정하지_못하면_두_수량을_비우고_사유를_남긴다() {
        applyPolicy("27464.102", "78000", Map.of("safetyMethod", "rss"));
        applyPolicy(null, null, Map.of("reason", "NO_LEAD_TIME"));

        InventoryItem item = inventoryItemRepository.findById(itemId).orElseThrow();
        assertThat(item.getReorderPoint()).isNull();
        assertThat(item.getTargetQty()).isNull();
        assertThat(item.getPolicyBasis()).containsExactlyEntriesOf(Map.of("reason", "NO_LEAD_TIME"));
    }

    @Test
    void 품목_수정_중에_운영_기준이_저장돼도_수정이_기준을_지우지_않는다() {
        tx.executeWithoutResult(s -> {
            InventoryItem editing = inventoryItemRepository.findById(itemId).orElseThrow();   // 사장님 수정 요청이 먼저 읽음 (기준 없음)
            applyPolicy("27464.102", "78000", Map.of("safetyMethod", "rss"));                // 그사이 매일 작업이 기준 저장 · 커밋
            editing.update("우유(서울)", ItemType.INGREDIENT, null, "팩", new BigDecimal("1000"));
        });

        Map<String, Object> row = row();
        assertThat(row.get("name")).isEqualTo("우유(서울)");
        assertThat((BigDecimal) row.get("reorder_point")).isEqualByComparingTo("27464.102");
        assertThat((BigDecimal) row.get("target_qty")).isEqualByComparingTo("78000");
    }

    @Test
    void 운영_기준_산정_중에_품목이_수정돼도_산정이_수정을_지우지_않는다() {
        tx.executeWithoutResult(s -> {
            InventoryItem job = inventoryItemRepository.findById(itemId).orElseThrow();       // 매일 작업이 먼저 읽음 (이름 "우유")
            newTx.executeWithoutResult(s2 -> inventoryItemRepository.findById(itemId).orElseThrow()
                    .update("우유(서울)", ItemType.INGREDIENT, null, "팩", new BigDecimal("1000")));   // 그사이 사장님 수정 · 커밋
            job.applyPolicy(new BigDecimal("27464.102"), new BigDecimal("78000"), Map.of("safetyMethod", "rss"));
        });

        Map<String, Object> row = row();
        assertThat(row.get("name")).isEqualTo("우유(서울)");
        assertThat((BigDecimal) row.get("reorder_point")).isEqualByComparingTo("27464.102");
    }

    @Test
    void 주_거래처는_읽기만_하고_품목을_수정해도_지우지_않는다() {
        Long supplierId = purchaseSupplierRepository.save(PurchaseSupplier.manual(storeId, "○○유통")).getId();
        jdbc.update("update item set default_supplier_id = ? where item_id = ?", supplierId, itemId);

        assertThat(inventoryItemRepository.findById(itemId).orElseThrow().getDefaultSupplierId()).isEqualTo(supplierId);

        tx.executeWithoutResult(s -> inventoryItemRepository.findById(itemId).orElseThrow()
                .update("우유(서울)", ItemType.INGREDIENT, null, "팩", new BigDecimal("1000")));
        assertThat(((Number) row().get("default_supplier_id")).longValue()).isEqualTo(supplierId);
    }
}
