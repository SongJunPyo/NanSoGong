package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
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

/** 품목 단가 이력 계약 메서드 (#72): unitCostsAt · recordManualCost */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuItemCostTest {

    @Autowired MenuCostService menuCostService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired ItemCostRepository itemCostRepository;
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

    // ---- 도우미 ----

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
