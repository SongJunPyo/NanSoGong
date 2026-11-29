package com.nansogong.dto;

import com.nansogong.dto.PosOrder.Line;
import com.nansogong.dto.PosOrder.Option;
import com.nansogong.model.SalesOrderStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** POS 주문 줄 합치기 · 입력 검증 (DB 없이). docs/rules/domain.md 판매 → 재고 차감 2 · 3 */
class PosOrderMergeTest {

    private static final Option SHOT = new Option("O001", "샷 추가", 1, new BigDecimal("500"));
    private static final Option SIZE_UP = new Option("O002", "사이즈업", 1, new BigDecimal("700"));

    private Line americano(int qty, Option... options) {
        return new Line("M001", "아메리카노", qty, 0, new BigDecimal("4500"), BigDecimal.ZERO, List.of(options));
    }

    private PosOrder order(Line... lines) {
        return new PosOrder("O-1", Instant.parse("2026-11-27T00:00:00Z"), null, SalesOrderStatus.COMPLETED,
                new BigDecimal("10000"), null, null, null, Map.of(), List.of(lines));
    }

    @Test
    void 같은_메뉴_같은_옵션은_한_줄로_합치고_수량을_더한다() {
        List<Line> lines = order(americano(1, SHOT), americano(2, SHOT)).mergedItems();

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().quantity()).isEqualTo(3);
        assertThat(lines.getFirst().options()).containsExactly(SHOT);
    }

    @Test
    void 옵션이_다르면_다른_줄로_둔다() {
        List<Line> lines = order(americano(1, SHOT), americano(1), americano(1, SIZE_UP)).mergedItems();

        assertThat(lines).hasSize(3);
    }

    @Test
    void 같은_옵션이_두_번_오면_하나로_합치고_qty를_더한다() {
        Line line = order(americano(1, SHOT, SHOT)).mergedItems().getFirst();

        assertThat(line.options()).hasSize(1);
        assertThat(line.options().getFirst().qty()).isEqualTo(2);
    }

    @Test
    void 샷_두_번과_샷_qty2는_같은_조합이다() {
        Option twoShots = new Option("O001", "샷 추가", 2, new BigDecimal("500"));
        List<Line> lines = order(americano(1, SHOT, SHOT), americano(1, twoShots)).mergedItems();

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().quantity()).isEqualTo(2);
    }

    @Test
    void 옵션_qty가_다르면_다른_조합이다() {
        Option twoShots = new Option("O001", "샷 추가", 2, new BigDecimal("500"));
        List<Line> lines = order(americano(1, SHOT), americano(1, twoShots)).mergedItems();

        assertThat(lines).hasSize(2);
    }

    @Test
    void 옵션_순서는_따지지_않는다() {
        List<Line> lines = order(americano(1, SHOT, SIZE_UP), americano(1, SIZE_UP, SHOT)).mergedItems();

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().options()).containsExactly(SHOT, SIZE_UP);   // 코드 순
    }

    @Test
    void 단가가_다르면_합치지_않는다() {
        Line discounted = new Line("M001", "아메리카노", 1, 0, new BigDecimal("4000"), BigDecimal.ZERO, List.of());
        List<Line> lines = order(americano(1), discounted).mergedItems();

        assertThat(lines).hasSize(2);
    }

    @Test
    void 금액_자릿수가_달라도_같은_값이면_합친다() {
        Line scaled = new Line("M001", "아메리카노", 1, 0, new BigDecimal("4500.00"), BigDecimal.ZERO,
                List.of(new Option("O001", "샷 추가", 1, new BigDecimal("500.0"))));
        List<Line> lines = order(americano(1, SHOT), scaled).mergedItems();

        assertThat(lines).hasSize(1);
    }

    @Test
    void 합칠_때_취소_수량과_할인도_더한다() {
        Line a = new Line("M001", "아메리카노", 2, 1, new BigDecimal("4500"), new BigDecimal("500"), List.of());
        Line b = new Line("M001", "아메리카노", 3, 2, new BigDecimal("4500"), new BigDecimal("1000"), List.of());
        Line merged = order(a, b).mergedItems().getFirst();

        assertThat(merged.quantity()).isEqualTo(5);
        assertThat(merged.canceledQuantity()).isEqualTo(3);
        assertThat(merged.discountAmount()).isEqualByComparingTo("1500");
    }

    @Test
    void 처음_나온_순서를_지킨다() {
        Line latte = new Line("M002", "카페라떼", 1, 0, new BigDecimal("5000"), BigDecimal.ZERO, List.of());
        List<Line> lines = order(latte, americano(1), latte).mergedItems();

        assertThat(lines).extracting(Line::posMenuCode).containsExactly("M002", "M001");
    }

    @Test
    void 말이_안_되는_값은_만들_때_막는다() {
        assertThatThrownBy(() -> americano(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, 2, new BigDecimal("4500"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, -1, new BigDecimal("4500"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Option("O001", "샷 추가", 0, new BigDecimal("500")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> order()).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 비어_있는_할인과_옵션은_0과_빈_목록으로_본다() {
        Line line = new Line("M001", "아메리카노", 1, 0, new BigDecimal("4500"), null, null);

        assertThat(line.discountAmount()).isEqualByComparingTo("0");
        assertThat(line.options()).isEmpty();
    }

    @Test
    void 같은_옵션_코드라도_가격이_다르면_합치지_않는다() {
        Option freeShot = new Option("O001", "샷 추가", 1, BigDecimal.ZERO);   // 쿠폰 등으로 무료인 샷
        Line line = order(americano(1, SHOT, freeShot)).mergedItems().getFirst();

        assertThat(line.options()).containsExactly(freeShot, SHOT);   // 코드 → 가격 순
    }

    @Test
    void 가격이_다른_같은_옵션은_순서가_달라도_같은_조합이다() {
        Option freeShot = new Option("O001", "샷 추가", 1, BigDecimal.ZERO);
        List<Line> lines = order(americano(1, SHOT, freeShot), americano(1, freeShot, SHOT)).mergedItems();

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().quantity()).isEqualTo(2);
    }

    @Test
    void 다시_보내도_매번_실패할_값은_만들_때_막는다() {
        BigDecimal price = new BigDecimal("4500");
        // 100자 초과 (표의 VARCHAR(100)) — 경계: 100자는 통과
        new Line("M001", "가".repeat(100), 1, 0, price, null, null);
        assertThatThrownBy(() -> new Line("M001", "가".repeat(101), 1, 0, price, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Line("M".repeat(101), "아메리카노", 1, 0, price, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PosOrder("O".repeat(101), Instant.parse("2026-11-27T00:00:00Z"), null,
                SalesOrderStatus.COMPLETED, price, null, null, null, Map.of(), List.of(americano(1))))
                .isInstanceOf(IllegalArgumentException.class);

        // 음수 금액 — 경계: 0 은 통과
        new Line("M001", "증정 아메리카노", 1, 0, BigDecimal.ZERO, null, null);
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, 0, new BigDecimal("-1"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, 0, price, new BigDecimal("-0.01"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PosOrder("O-1", Instant.parse("2026-11-27T00:00:00Z"), null,
                SalesOrderStatus.COMPLETED, new BigDecimal("-100"), null, null, null, Map.of(), List.of(americano(1))))
                .isInstanceOf(IllegalArgumentException.class);

        // DECIMAL(19,2) 를 넘는 금액
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, 0, new BigDecimal("100000000000000000"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 옵션_가격은_음수도_받지만_줄_금액이_음수면_막는다() {
        Option sizeDown = new Option("O009", "사이즈 다운", 1, new BigDecimal("-500"));

        // 4500 − 500 = 4000 → 통과
        Line ok = new Line("M001", "아메리카노", 2, 0, new BigDecimal("4500"), null, List.of(sizeDown));
        assertThat(ok.options()).containsExactly(sizeDown);

        // (4500 − 500) × 1 − 할인 5000 = −1000 → 막음. 경계: 할인 4000 이면 0원으로 통과
        new Line("M001", "아메리카노", 1, 0, new BigDecimal("4500"), new BigDecimal("4000"), List.of(sizeDown));
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, 0, new BigDecimal("4500"), new BigDecimal("5000"), List.of(sizeDown)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 금액은_소수_둘째_자리까지_정확히_표현되는_값만_받는다() {
        Instant at = Instant.parse("2026-11-27T00:00:00Z");
        // 통과: 끝의 0 은 자릿수로 보지 않는다 (4500.000 = 4500, 4500.500 = 4500.5)
        new Line("M001", "아메리카노", 1, 0, new BigDecimal("4500.000"), new BigDecimal("0.500"),
                List.of(new Option("O001", "샷 추가", 1, new BigDecimal("500.10"))));
        new PosOrder("O-1", at, null, SalesOrderStatus.COMPLETED, new BigDecimal("4500.990"), new BigDecimal("0.010"),
                null, null, Map.of(), List.of(americano(1)));

        // 거부: 저장할 때 반올림이 필요한 값 (4500.005 → 4500.01 로 바뀌면 재수신 때 같은 줄을 못 찾는다)
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, 0, new BigDecimal("4500.005"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Line("M001", "아메리카노", 1, 0, new BigDecimal("4500"), new BigDecimal("0.001"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Option("O001", "샷 추가", 1, new BigDecimal("500.005")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Option("O009", "사이즈 다운", 1, new BigDecimal("-500.005")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PosOrder("O-1", at, null, SalesOrderStatus.COMPLETED, new BigDecimal("4500.005"),
                null, null, null, Map.of(), List.of(americano(1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PosOrder("O-1", at, null, SalesOrderStatus.COMPLETED, new BigDecimal("4500"),
                new BigDecimal("0.009"), null, null, Map.of(), List.of(americano(1))))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
