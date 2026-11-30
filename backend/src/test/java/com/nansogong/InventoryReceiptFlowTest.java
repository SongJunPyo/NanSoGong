package com.nansogong;

import com.nansogong.dto.InventoryTransactionResponse;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderItem;
import com.nansogong.model.PurchaseReceiptItem;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseOrderItemRepository;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryStockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 재고 입고 반영 계약 (InventoryStockService.recordReceipt): 장부 RECEIPT 기록 · 중복 방지 · 입력 검증을 실제 DB(Testcontainers)로 확인한다.
 * 입고 확인 행(receipt_item)은 발주 API 를 거치지 않고 Repository 로 직접 넣는다 (발주 → 입고 확정 흐름은 PurchaseReceiptFlowTest).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryReceiptFlowTest {

    @Autowired InventoryStockService inventoryStockService;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired InventoryTransactionRepository inventoryTransactionRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired PurchaseOrderRepository purchaseOrderRepository;
    @Autowired PurchaseOrderItemRepository purchaseOrderItemRepository;
    @Autowired PurchaseReceiptItemRepository purchaseReceiptItemRepository;

    private final Instant t0 = Instant.now().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.HOURS);

    Long memberId, storeId, milkId;

    @BeforeEach
    void setUp() {
        memberId = newMember();
        storeId = newStore(memberId);
        milkId = newItem(storeId, "우유");
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, milkId, new BigDecimal("2000"), t0, null));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long newItem(Long store, String name) {
        return inventoryItemRepository.save(
                InventoryItem.create(store, name, ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();
    }

    /** 입고 확인 행 하나 (우유 발주 줄에 정상 10팩) → receipt_item_id */
    private Long receiptRow(Long itemId) {
        PurchaseSupplier supplier = purchaseSupplierRepository.save(PurchaseSupplier.manual(storeId, "○○유통"));
        PurchaseOrder order = purchaseOrderRepository.save(PurchaseOrder.manual(storeId, supplier.getId(), new BigDecimal("30000"),
                null, t0, null, null, "TEST:" + UUID.randomUUID()));
        PurchaseOrderItem line = purchaseOrderItemRepository.save(PurchaseOrderItem.ordered(storeId, order.getId(), itemId,
                new BigDecimal("10"), new BigDecimal("1000"), new BigDecimal("3000"), "우유 1L", null, "팩"));
        return purchaseReceiptItemRepository.save(PurchaseReceiptItem.confirm(line, new BigDecimal("10"), BigDecimal.ZERO,
                BigDecimal.ZERO, t0.plus(Duration.ofHours(1)), null, Instant.now(), "TEST:" + UUID.randomUUID(), null)).getId();
    }

    private InventoryTransactionResponse recordInTx(Long itemId, Long receiptItemId, String qty, Instant at) {
        return recordInTx(itemId, receiptItemId, qty, "3", at);
    }

    private InventoryTransactionResponse recordInTx(Long itemId, Long receiptItemId, String qty, String unitCost, Instant at) {
        return new TransactionTemplate(transactionManager).execute(s -> inventoryStockService.recordReceipt(storeId, itemId,
                receiptItemId, qty == null ? null : new BigDecimal(qty), unitCost == null ? null : new BigDecimal(unitCost), at));
    }

    private BigDecimal stock(Long itemId) {
        return inventoryStockService.getStock(memberId, storeId, itemId, null).estimatedQty();
    }

    private List<InventoryTransaction> receiptRows(Long itemId) {
        return inventoryTransactionRepository.findAll().stream()
                .filter(t -> t.getItemId().equals(itemId) && t.getTxnType() == InventoryTransactionType.RECEIPT).toList();
    }

    private static HttpStatus status(Throwable e) {
        return HttpStatus.valueOf(((ResponseStatusException) e).getStatusCode().value());
    }

    @Test
    void 입고를_반영하면_장부에_RECEIPT_가_더해지고_추정_재고가_늘어난다() {
        Long receiptItemId = receiptRow(milkId);
        Instant arrivedAt = t0.plus(Duration.ofHours(1));

        InventoryTransactionResponse result = recordInTx(milkId, receiptItemId, "10000", arrivedAt);

        assertThat(result.txnType()).isEqualTo(InventoryTransactionType.RECEIPT);
        assertThat(result.qtyDelta()).isEqualByComparingTo("10000");
        assertThat(result.occurredAt()).isEqualTo(arrivedAt);
        InventoryTransaction row = inventoryTransactionRepository.findById(result.id()).orElseThrow();
        assertThat(row.getReceiptItemId()).isEqualTo(receiptItemId);
        assertThat(row.getIdempotencyKey()).isEqualTo("RECEIPT:" + receiptItemId);
        assertThat(row.getUnitCost()).isEqualByComparingTo("3");   // 관리 단위(ml) 1당 단가
        assertThat(stock(milkId)).isEqualByComparingTo("12000");
    }

    @Test
    void 같은_입고_확인으로_다시_부르면_처음_기록을_돌려주고_한_번만_더한다() {
        Long receiptItemId = receiptRow(milkId);
        Instant arrivedAt = t0.plus(Duration.ofHours(1));

        InventoryTransactionResponse first = recordInTx(milkId, receiptItemId, "10000", arrivedAt);
        InventoryTransactionResponse again = recordInTx(milkId, receiptItemId, "10000", arrivedAt);

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(receiptRows(milkId)).hasSize(1);
        assertThat(stock(milkId)).isEqualByComparingTo("12000");
    }

    @Test
    void 트랜잭션_밖에서는_부를_수_없다() {
        Long receiptItemId = receiptRow(milkId);
        assertThatThrownBy(() -> inventoryStockService.recordReceipt(storeId, milkId, receiptItemId, new BigDecimal("1"),
                new BigDecimal("3"), t0.plusSeconds(60)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(receiptRows(milkId)).isEmpty();
    }

    @Test
    void 수량이_0_이하이거나_소수_넷째_자리면_400() {
        Long receiptItemId = receiptRow(milkId);
        Instant at = t0.plus(Duration.ofHours(1));
        for (String qty : new String[]{"0", "-1", "0.0001", null}) {
            assertThatThrownBy(() -> recordInTx(milkId, receiptItemId, qty, at))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThat(recordInTx(milkId, receiptItemId, "1.500", at).qtyDelta()).isEqualByComparingTo("1.5");   // 끝의 0 은 자릿수로 세지 않는다
    }

    @Test
    void 단가가_음수이거나_소수_다섯째_자리면_400_비우면_단가_없이_기록한다() {
        Long receiptItemId = receiptRow(milkId);
        Instant at = t0.plus(Duration.ofHours(1));
        for (String unitCost : new String[]{"-1", "0.00001"}) {
            assertThatThrownBy(() -> recordInTx(milkId, receiptItemId, "1", unitCost, at))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        InventoryTransactionResponse result = recordInTx(milkId, receiptItemId, "1", null, at);
        assertThat(inventoryTransactionRepository.findById(result.id()).orElseThrow().getUnitCost()).isNull();
    }

    @Test
    void 다른_매장_품목이면_400() {
        Long otherStore = newStore(newMember());
        Long otherItem = newItem(otherStore, "남의 우유");
        Long receiptItemId = receiptRow(milkId);

        assertThatThrownBy(() -> recordInTx(otherItem, receiptItemId, "1000", t0.plusSeconds(60)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(receiptRows(otherItem)).isEmpty();
    }

    @Test
    void 사용_중지_품목과_초기_재고_없는_품목도_장부에_남긴다() {
        Long beanId = newItem(storeId, "원두");   // 초기 재고 없음
        InventoryItem milk = inventoryItemRepository.findById(milkId).orElseThrow();
        milk.deactivate();
        inventoryItemRepository.save(milk);

        recordInTx(milkId, receiptRow(milkId), "1000", t0.plus(Duration.ofHours(1)));
        recordInTx(beanId, receiptRow(beanId), "1000", t0.plus(Duration.ofHours(1)));

        assertThat(receiptRows(milkId)).hasSize(1);
        assertThat(receiptRows(beanId)).hasSize(1);
        assertThat(stock(milkId)).isEqualByComparingTo("3000");
        assertThat(stock(beanId)).isNull();   // 기준점이 없으면 미설정 (0 이 아님)
    }

    @Test
    void 기준점_이전에_도착한_입고는_장부에_남지만_계산에서_빠진다() {
        recordInTx(milkId, receiptRow(milkId), "5000", t0.minus(Duration.ofHours(1)));

        assertThat(receiptRows(milkId)).hasSize(1);
        assertThat(stock(milkId)).isEqualByComparingTo("2000");
    }
}
