package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.ReceiptCostLine;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 품목 단가 이력 계약 메서드 (#72, #314): unitCostsAt · recordManualCost · recordReceiptCosts */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuItemCostTest {

    @Autowired MenuCostService menuCostService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired ItemCostRepository itemCostRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired JdbcTemplate jdbc;

    static final Instant START = Instant.parse("2024-01-01T00:00:00Z");
    static final Instant RAISED = Instant.parse("2025-07-01T00:00:00Z");   // 원두 단가 인상

    Long storeId, otherStoreId, beanId, cupId, syrupId, otherItemId;

    @BeforeEach
    void setUp() {
        Long memberId = memberRepository.save(Member.create("item-cost-test", "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "단가카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        otherStoreId = storeRepository.save(Store.create(memberId, "%09d2".formatted(memberId), "다른카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        beanId = item(storeId, "원두", "G");
        cupId = item(storeId, "ICE컵", "EA");
        syrupId = item(storeId, "바닐라 시럽", "ML");       // 단가 기록 없음
        otherItemId = item(otherStoreId, "남의 원두", "G");

        cost(storeId, beanId, "30", START);
        cost(storeId, beanId, "34", RAISED);
        cost(storeId, cupId, "160", START);
        cost(otherStoreId, otherItemId, "28", START);
    }

    // ---- unitCostsAt ----

    @Test
    void 시점마다_그때_단가를_준다() {
        Map<Long, BigDecimal> before = menuCostService.unitCostsAt(storeId, List.of(beanId, cupId), RAISED.minusSeconds(1));
        assertThat(before).containsOnlyKeys(beanId, cupId);
        assertThat(before.get(beanId)).isEqualByComparingTo("30");
        assertThat(before.get(cupId)).isEqualByComparingTo("160");

        // 적용 시작 시각과 같은 시각이면 새 단가 (적용 시작 ≤ at)
        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId), RAISED).get(beanId)).isEqualByComparingTo("34");
    }

    @Test
    void 단가가_없거나_다른_매장_품목은_맵에서_빠진다() {
        Map<Long, BigDecimal> costs = menuCostService.unitCostsAt(storeId, List.of(beanId, syrupId, otherItemId), Instant.now());
        assertThat(costs).containsOnlyKeys(beanId);
    }

    @Test
    void 미래부터_적용되는_단가는_쓰지_않는다() {
        cost(storeId, cupId, "999", Instant.now().plus(30, ChronoUnit.DAYS));
        assertThat(menuCostService.unitCostsAt(storeId, List.of(cupId), Instant.now()).get(cupId)).isEqualByComparingTo("160");
    }

    @Test
    void 품목_목록이_비면_빈_맵() {
        assertThat(menuCostService.unitCostsAt(storeId, List.of(), Instant.now())).isEmpty();
        assertThat(menuCostService.unitCostsAt(storeId, null, Instant.now())).isEmpty();
    }

    @Test
    void 같은_품목이_여러_번_와도_한_번만() {
        Map<Long, BigDecimal> costs = menuCostService.unitCostsAt(storeId, List.of(beanId, beanId), Instant.now());
        assertThat(costs).containsOnlyKeys(beanId);
    }

    // ---- recordManualCost ----

    @Test
    void 직접_입력_단가를_저장하면_그_시각부터_조회된다() {
        Instant changed = Instant.parse("2026-11-29T01:23:45.123456789Z");
        menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("12.3456"), changed);

        ItemCost saved = itemCostRepository.findFirstByItemIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(syrupId, Instant.now()).orElseThrow();
        assertThat(saved.getSource()).isEqualTo(ItemCostSource.MANUAL);
        assertThat(saved.getStoreId()).isEqualTo(storeId);
        assertThat(saved.getRefId()).isNull();
        assertThat(saved.getEffectiveFrom()).isEqualTo(changed.truncatedTo(ChronoUnit.MICROS));   // DB 정밀도로 맞춘다
        assertThat(menuCostService.unitCostsAt(storeId, List.of(syrupId), changed).get(syrupId)).isEqualByComparingTo("12.3456");
        assertThat(menuCostService.unitCostsAt(storeId, List.of(syrupId), changed.minusSeconds(1))).isEmpty();
    }

    @Test
    void 영원_단가도_저장된다() {
        menuCostService.recordManualCost(storeId, syrupId, BigDecimal.ZERO, Instant.parse("2026-11-29T00:00:00Z"));
        assertThat(menuCostService.unitCostsAt(storeId, List.of(syrupId), Instant.now()).get(syrupId)).isEqualByComparingTo("0");
    }

    @Test
    void 다른_매장_품목이면_400_저장_안_됨() {
        long before = itemCostRepository.count();
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordManualCost(storeId, otherItemId, new BigDecimal("10"), Instant.now()));
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordManualCost(storeId, Long.MAX_VALUE, new BigDecimal("10"), Instant.now()));
        assertThat(itemCostRepository.count()).isEqualTo(before);
    }

    @Test
    void 단가_값이_잘못되면_400() {
        Instant at = Instant.parse("2026-11-29T00:00:00Z");
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("-0.0001"), at));
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("1.23456"), at));          // 소수 다섯째 자리
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("1234567890123456"), at)); // 정수 16자리
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordManualCost(storeId, syrupId, null, at));
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("1"), null));
        assertThat(menuCostService.unitCostsAt(storeId, List.of(syrupId), Instant.now())).isEmpty();
    }

    @Test
    void 끝자리_0은_자릿수로_세지_않는다() {
        // 1.230000 은 소수 넷째 자리를 넘지 않는 값이다
        menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("1.230000"), Instant.parse("2026-11-29T00:00:00Z"));
        assertThat(menuCostService.unitCostsAt(storeId, List.of(syrupId), Instant.now()).get(syrupId)).isEqualByComparingTo("1.23");
    }

    @Test
    void 같은_품목_같은_적용_시각이면_409() {
        Instant at = Instant.parse("2026-11-29T00:00:00Z");
        menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("10"), at);
        assertStatus(HttpStatus.CONFLICT, () -> menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("11"), at));
        // 나노초만 다른 시각도 DB 에서는 같은 시각이라 409
        assertStatus(HttpStatus.CONFLICT, () -> menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("12"), at.plusNanos(500)));
        assertThat(menuCostService.unitCostsAt(storeId, List.of(syrupId), Instant.now()).get(syrupId)).isEqualByComparingTo("10");
    }

    // ---- recordReceiptCosts (#314) ----

    static final Instant RECEIVED = Instant.parse("2026-11-30T09:00:00.123456789Z");

    @Test
    void 입고_단가는_확정_시각부터_쓰이고_지난_시점은_그대로() {
        menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 101L, "40", "1000")), RECEIVED);

        Instant from = RECEIVED.truncatedTo(ChronoUnit.MICROS);
        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId), from.minusNanos(1000)).get(beanId)).isEqualByComparingTo("34");
        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId), from).get(beanId)).isEqualByComparingTo("40");

        ItemCost saved = itemCostRepository.findFirstByItemIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(beanId, Instant.now()).orElseThrow();
        assertThat(saved.getSource()).isEqualTo(ItemCostSource.RECEIPT_PRICE);
        assertThat(saved.getRefId()).isEqualTo(101L);
        assertThat(saved.getStoreId()).isEqualTo(storeId);
        assertThat(saved.getEffectiveFrom()).isEqualTo(from);
        // 품목 현재 단가 사본도 맞춘다
        assertThat(inventoryItemRepository.findById(beanId).orElseThrow().getUnitCost()).isEqualByComparingTo("40");
    }

    @Test
    void 같은_품목_여러_줄은_수량_가중_평균_한_줄() {
        // (40 × 1000 + 46 × 500) / 1500 = 42
        menuCostService.recordReceiptCosts(storeId, List.of(
                receipt(beanId, 202L, "46", "500"),
                receipt(beanId, 201L, "40", "1000"),
                receipt(cupId, 203L, "170", "50")), RECEIVED);

        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId, cupId), Instant.now()))
                .satisfies(costs -> {
                    assertThat(costs.get(beanId)).isEqualByComparingTo("42");
                    assertThat(costs.get(cupId)).isEqualByComparingTo("170");
                });
        assertThat(receiptRows(beanId)).containsExactly(201L);   // 한 줄, ref_id 는 가장 작은 입고 품목
    }

    @Test
    void 같은_입고_품목은_두_번_기록하지_않는다() {
        menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 301L, "40", "1000")), RECEIVED);
        menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 301L, "99", "1000")), RECEIVED.plusSeconds(60));

        assertThat(receiptRows(beanId)).containsExactly(301L);
        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId), Instant.now()).get(beanId)).isEqualByComparingTo("40");
    }

    @Test
    void 같은_품목_여러_줄_묶음을_다시_넘겨도_두_번_기록하지_않는다() {
        menuCostService.recordReceiptCosts(storeId, List.of(
                receipt(beanId, 601L, "40", "1000"),
                receipt(beanId, 602L, "46", "500")), RECEIVED);
        // 같은 묶음 재호출 (순서 바뀜, 다른 품목 새 줄과 함께). 묶음의 602 가 새로 기록되면 안 된다
        menuCostService.recordReceiptCosts(storeId, List.of(
                receipt(beanId, 602L, "46", "500"),
                receipt(beanId, 601L, "40", "1000"),
                receipt(cupId, 603L, "170", "50")), RECEIVED.plusSeconds(60));

        assertThat(receiptRows(beanId)).containsExactly(601L);
        assertThat(receiptRows(cupId)).containsExactly(603L);   // 새 품목 묶음은 기록된다
        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId), Instant.now()).get(beanId)).isEqualByComparingTo("42");
    }

    @Test
    void 확정보다_나중_직접_입력_단가가_먼저_저장돼_있으면_사본은_그_값을_유지한다() {
        // 확정(RECEIVED)이 늦게 끝나는 사이 1분 뒤 시각의 직접 입력 50 이 먼저 저장됨
        jdbc.update("UPDATE item SET unit_cost = 50 WHERE item_id = ?", beanId);
        menuCostService.recordManualCost(storeId, beanId, new BigDecimal("50"), RECEIVED.plusSeconds(60));

        menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 701L, "40", "1000")), RECEIVED);

        assertThat(receiptRows(beanId)).containsExactly(701L);   // 이력에는 남는다
        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId), Instant.now()).get(beanId)).isEqualByComparingTo("50");
        assertThat(inventoryItemRepository.findById(beanId).orElseThrow().getUnitCost()).isEqualByComparingTo("50");
    }

    @Test
    void 같은_시각에_직접_입력_단가가_있으면_입고_단가가_쓰인다() {
        menuCostService.recordManualCost(storeId, beanId, new BigDecimal("38"), RECEIVED);
        menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 401L, "40", "1000")), RECEIVED);

        assertThat(menuCostService.unitCostsAt(storeId, List.of(beanId), Instant.now()).get(beanId)).isEqualByComparingTo("40");
        assertThat(itemCostRepository.findFirstByItemIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(beanId, Instant.now())
                .orElseThrow().getEffectiveFrom()).isEqualTo(RECEIVED.truncatedTo(ChronoUnit.MICROS).plus(1, ChronoUnit.MICROS));
    }

    @Test
    void 입고_단가_값이_잘못되면_400_아무것도_저장_안_됨() {
        long before = itemCostRepository.count();
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordReceiptCosts(storeId,
                List.of(receipt(beanId, 501L, "40", "1000"), receipt(otherItemId, 502L, "40", "1000")), RECEIVED));
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 503L, "40", "0")), RECEIVED));
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 504L, "-1", "10")), RECEIVED));
        assertStatus(HttpStatus.BAD_REQUEST, () -> menuCostService.recordReceiptCosts(storeId, List.of(receipt(beanId, 505L, "40", "10")), null));
        assertThat(itemCostRepository.count()).isEqualTo(before);
    }

    @Test
    void 입고_줄이_없으면_아무것도_안_한다() {
        long before = itemCostRepository.count();
        menuCostService.recordReceiptCosts(storeId, List.of(), RECEIVED);
        assertThat(itemCostRepository.count()).isEqualTo(before);
    }

    // ---- 도우미 ----

    private static ReceiptCostLine receipt(Long itemId, Long receiptItemId, String unitCost, String qty) {
        return new ReceiptCostLine(itemId, receiptItemId, new BigDecimal(unitCost), new BigDecimal(qty));
    }

    private List<Long> receiptRows(Long itemId) {
        return jdbc.queryForList("SELECT ref_id FROM item_cost WHERE item_id = ? AND source = 'RECEIPT_PRICE'", Long.class, itemId);
    }

    private Long item(Long store, String name, String unit) {
        return jdbc.queryForObject(
                "INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', ?) RETURNING item_id",
                Long.class, store, name, unit);
    }

    private void cost(Long store, Long itemId, String unitCost, Instant from) {
        itemCostRepository.saveAndFlush(ItemCost.create(store, itemId, new BigDecimal(unitCost), from, ItemCostSource.MANUAL, null));
    }

    private void assertStatus(HttpStatus expected, Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(expected));
    }
}
