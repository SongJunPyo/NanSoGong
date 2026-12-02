package com.nansogong.service;

import com.nansogong.dto.InventorySaleCost;
import com.nansogong.dto.InventorySaleCostQuery;
import com.nansogong.model.InventorySaleCostStatus;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import com.nansogong.repository.InventoryTransactionRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 판매 항목 재료 원가 판정 (InventoryCostService.judge, #146). DB 없이 장부 행만 만들어 확인한다.
 * 예: 라떼 1잔 = 우유 200ml(1ml 2.5원) + 원두 18g(1g 25원) → 500 + 450 = 950원
 */
class InventoryCostServiceTest {

    static final Long STORE = 1L, MILK = 10L, BEAN = 11L, ITEM = 100L;
    static final Instant AT = Instant.parse("2026-11-26T23:30:00Z");

    final InventoryTransactionRepository repository = mock(InventoryTransactionRepository.class);
    final InventoryCostService service = new InventoryCostService(repository);

    @Test
    void 변경_시각은_빈_목록이면_DB를_조회하지_않고_null이다() {
        assertThat(service.lastCostChangedAt(STORE, List.of())).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    void 변경_시각은_장부가_없으면_null이다() {
        when(repository.findLastCostChangedAt(STORE, List.of(ITEM),
                List.of(InventoryTransactionType.SALE, InventoryTransactionType.CANCEL))).thenReturn(null);

        assertThat(service.lastCostChangedAt(STORE, List.of(ITEM))).isNull();
    }

    @Test
    void 변경_시각은_중복을_빼고_천_개씩_조회한_결과_중_최신이다() {
        List<Long> uniqueIds = LongStream.rangeClosed(1, 2001).boxed().toList();
        List<Long> ids = new ArrayList<>(uniqueIds);
        ids.addAll(uniqueIds);   // 중복 때문에 불필요한 묶음을 더 조회하지 않는다
        List<InventoryTransactionType> types = List.of(InventoryTransactionType.SALE, InventoryTransactionType.CANCEL);
        Instant latest = AT.plusSeconds(60);
        when(repository.findLastCostChangedAt(eq(STORE), anyCollection(), eq(types)))
                .thenReturn(AT, latest, null);

        assertThat(service.lastCostChangedAt(STORE, ids)).isEqualTo(latest);

        verify(repository).findLastCostChangedAt(STORE, uniqueIds.subList(0, 1000), types);
        verify(repository).findLastCostChangedAt(STORE, uniqueIds.subList(1000, 2000), types);
        verify(repository).findLastCostChangedAt(STORE, uniqueIds.subList(2000, 2001), types);
        verifyNoMoreInteractions(repository);
        assertThat(ids).hasSize(4002);   // 부르는 쪽 목록은 바꾸지 않는다
    }

    private static InventoryTransaction sale(Long itemId, String qty, String unitCost) {
        return InventoryTransaction.sale(STORE, itemId, ITEM, new BigDecimal(qty), unitCost == null ? null : new BigDecimal(unitCost), AT);
    }

    private static InventoryTransaction cancel(InventoryTransaction sale, String qty, int cumulative) {
        return InventoryTransaction.cancel(sale, new BigDecimal(qty), AT.plusSeconds(600), cumulative);
    }

    private static Optional<InventorySaleCost> judge(int quantity, int canceled, InventoryTransaction... rows) {
        return InventoryCostService.judge(new InventorySaleCostQuery(ITEM, quantity, canceled), List.of(rows));
    }

    @Test
    void 장부가_있고_취소가_없으면_판매_수량_전체_원가() {
        // 라떼 2잔: 우유 −400 × 2.5 = 1000, 원두 −36 × 25 = 900
        Optional<InventorySaleCost> cost = judge(2, 0, sale(MILK, "-400", "2.5"), sale(BEAN, "-36", "25"));

        assertThat(cost).hasValueSatisfying(c -> {
            assertThat(c.status()).isEqualTo(InventorySaleCostStatus.CONFIRMED);
            assertThat(c.cost()).isEqualByComparingTo("1900");
        });
    }

    @Test
    void 부분_취소가_장부에_환원됐으면_남은_수량만큼만() {
        // 라떼 3잔 중 1잔 취소 → 우유 −600 + 200, 원두 −54 + 18 → 2잔 = 1900
        InventoryTransaction milk = sale(MILK, "-600", "2.5");
        InventoryTransaction bean = sale(BEAN, "-54", "25");

        Optional<InventorySaleCost> cost = judge(3, 1, milk, bean, cancel(milk, "200", 1), cancel(bean, "18", 1));

        assertThat(cost).hasValueSatisfying(c -> assertThat(c.cost()).isEqualByComparingTo("1900"));
    }

    @Test
    void 취소가_늘었는데_장부에_아직_환원되지_않았으면_CANCEL_PENDING() {
        InventoryTransaction milk = sale(MILK, "-600", "2.5");

        // 장부는 1잔까지 환원, 지금 누적 취소 2잔
        Optional<InventorySaleCost> cost = judge(3, 2, milk, cancel(milk, "200", 1));
        // 장부에 환원이 하나도 없는데 취소 1잔
        Optional<InventorySaleCost> none = judge(3, 1, milk);

        assertThat(cost).contains(InventorySaleCost.unconfirmed(InventorySaleCostStatus.CANCEL_PENDING));
        assertThat(none).contains(InventorySaleCost.unconfirmed(InventorySaleCostStatus.CANCEL_PENDING));
    }

    @Test
    void 장부의_누적_취소가_더_크면_장부_기준으로_계산한다() {
        // 부르는 쪽이 판매를 읽은 뒤 취소가 들어와 환원까지 끝난 경우: 읽은 값 1, 장부 2
        InventoryTransaction milk = sale(MILK, "-600", "2.5");

        Optional<InventorySaleCost> cost = judge(3, 1, milk, cancel(milk, "200", 1), cancel(milk, "200", 2));

        assertThat(cost).hasValueSatisfying(c -> assertThat(c.cost()).isEqualByComparingTo("500"));
    }

    @Test
    void 재료_하나라도_단가가_없으면_항목_전체가_NO_UNIT_COST() {
        Optional<InventorySaleCost> cost = judge(1, 0, sale(MILK, "-200", "2.5"), sale(BEAN, "-18", null));

        assertThat(cost).contains(InventorySaleCost.unconfirmed(InventorySaleCostStatus.NO_UNIT_COST));
    }

    @Test
    void 단가가_없어도_취소_대기보다_NO_UNIT_COST_가_먼저() {
        Optional<InventorySaleCost> cost = judge(2, 1, sale(MILK, "-400", null));

        assertThat(cost).contains(InventorySaleCost.unconfirmed(InventorySaleCostStatus.NO_UNIT_COST));
    }

    @Test
    void 수량_0인_판매_차감_행은_단가가_없어도_원가와_상관없다() {
        // 디카페인 변경처럼 사용량 합이 0 인 품목 (지금 차감은 이런 행을 쓰지 않지만 데모 데이터에는 있을 수 있다)
        Optional<InventorySaleCost> cost = judge(1, 0, sale(MILK, "-200", "2.5"), sale(BEAN, "0", null));

        assertThat(cost).hasValueSatisfying(c -> {
            assertThat(c.status()).isEqualTo(InventorySaleCostStatus.CONFIRMED);
            assertThat(c.cost()).isEqualByComparingTo("500");
        });
    }

    @Test
    void 판매_차감_행이_없고_전부_취소된_판매면_원가_0() {
        assertThat(judge(2, 2)).hasValueSatisfying(c -> {
            assertThat(c.status()).isEqualTo(InventorySaleCostStatus.CONFIRMED);
            assertThat(c.cost()).isEqualByComparingTo("0");
        });
    }

    @Test
    void 판매_차감_행이_없는데_남은_수량이_있으면_결과에서_뺀다() {
        // 다른 매장 · 없는 항목 · 자료 이상: 0원으로 주지 않는다
        assertThat(judge(2, 0)).isEmpty();
        assertThat(judge(2, 1)).isEmpty();
    }

    @Test
    void 소수_단가와_소수_사용량은_반올림하지_않는다() {
        // 원두 18.5g × 3잔 = −55.5g, 1g 25.1234원 → 1394.3487
        Optional<InventorySaleCost> cost = judge(3, 0, sale(BEAN, "-55.5", "25.1234"));

        assertThat(cost).hasValueSatisfying(c -> assertThat(c.cost()).isEqualByComparingTo("1394.3487"));
    }

    @Test
    void 전부_취소가_장부에_환원됐으면_원가_0() {
        InventoryTransaction milk = sale(MILK, "-400", "2.5");

        Optional<InventorySaleCost> cost = judge(2, 2, milk, cancel(milk, "400", 2));

        assertThat(cost).hasValueSatisfying(c -> {
            assertThat(c.status()).isEqualTo(InventorySaleCostStatus.CONFIRMED);
            assertThat(c.cost()).isEqualByComparingTo("0");
        });
    }
}
