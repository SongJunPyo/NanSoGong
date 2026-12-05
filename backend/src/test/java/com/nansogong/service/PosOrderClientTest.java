package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PosOrder;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PosOrderClientTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final PosOrderClient client = new PosOrderClient(mock(RestClient.class), json, mock(AppProperties.class));

    @Test
    void 매장과_포장_주문을_판매_입력으로_바꾼다() {
        var dineIn = client.toPosOrder(json.readTree(order("HERE")));
        var takeout = client.toPosOrder(json.readTree(order("TOGO")));

        assertThat(dineIn.orderType()).isEqualTo(SalesOrderType.DINE_IN);
        assertThat(takeout.orderType()).isEqualTo(SalesOrderType.TAKEOUT);
        assertThat(dineIn.status()).isEqualTo(SalesOrderStatus.COMPLETED);
        assertThat(dineIn.items().getFirst().posMenuCode()).isEqualTo("아메리카노");
        assertThat(dineIn.items().getFirst().options().getFirst().code()).isEqualTo("온도:ICE");
        assertThat(dineIn.discountAmount()).isEqualByComparingTo("500");
    }

    @Test
    void 취소_주문은_줄_전체를_취소하고_혼합_유형은_주문은_알수없음_줄은_각자_유형으로_둔다() {
        var cancelled = client.toPosOrder(json.readTree(order("HERE").replace("COMPLETED", "CANCELLED")));
        var mixed = client.toPosOrder(json.readTree(order("HERE").replace("\"lineItems\":[", "\"lineItems\":["
                + line("TOGO") + ",")));

        assertThat(cancelled.items().getFirst().canceledQuantity()).isEqualTo(2);
        assertThat(mixed.orderType()).isEqualTo(SalesOrderType.UNKNOWN);
        assertThat(mixed.items()).extracting(PosOrder.Line::orderType)
                .containsExactly(SalesOrderType.TAKEOUT, SalesOrderType.DINE_IN);
    }

    @Test
    void 주문_전체_할인을_줄_금액_비율로_나눠_줄_합계가_결제액과_같다() {
        // 4,500 + 3,000 = 7,500 에서 쿠폰 1,000 → 결제 6,500
        var order = client.toPosOrder(json.readTree(orderOf(6500, -1000,
                simpleLine("아메리카노", 4500, 1, "[]"), simpleLine("카페라떼", 3000, 1, "[]"))));

        assertThat(order.items()).extracting(PosOrder.Line::discountAmount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("600"), new BigDecimal("400"));
    }

    @Test
    void 나눠지지_않는_끝수는_1원씩_한_줄에만_더한다() {
        var order = client.toPosOrder(json.readTree(orderOf(2000, -1000,
                simpleLine("A", 1000, 1, "[]"), simpleLine("B", 1000, 1, "[]"), simpleLine("C", 1000, 1, "[]"))));

        assertThat(order.items()).extracting(PosOrder.Line::discountAmount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("334"), new BigDecimal("333"), new BigDecimal("333"));
    }

    @Test
    void 줄_할인은_그대로_두고_결제액과의_차이만_더_나눈다() {
        // 4,500 × 2 − 줄 할인 300 = 8,700. 결제 8,500 → 주문 할인 200 만 더한다
        var order = client.toPosOrder(json.readTree(orderOf(8500, -500,
                simpleLine("아메리카노", 4500, 2, "[{\"amount\":300}]"))));

        assertThat(order.items().getFirst().discountAmount()).isEqualByComparingTo("500");
    }

    @Test
    void 결제액이_줄_합계와_같거나_취소_주문이면_나누지_않는다() {
        String noGap = orderOf(4500, 0, simpleLine("아메리카노", 4500, 1, "[]"));
        String cancelled = orderOf(0, 0, simpleLine("아메리카노", 4500, 1, "[]")).replace("COMPLETED", "CANCELLED");

        assertThat(client.toPosOrder(json.readTree(noGap)).items().getFirst().discountAmount()).isZero();
        assertThat(client.toPosOrder(json.readTree(cancelled)).items().getFirst().discountAmount()).isZero();
    }

    private static String orderOf(int total, int discount, String... lines) {
        return """
                {"id":"O-2","orderState":"COMPLETED","createdAt":"2026-12-05T03:00:00Z",
                 "updatedAt":"2026-12-05T03:01:00Z","chargePrice":{"totalAmount":%d,"discountAmount":%d},
                 "lineItems":[%s]}
                """.formatted(total, discount, String.join(",", lines));
    }

    private static String simpleLine(String title, int price, int quantity, String discounts) {
        return """
                {"diningOption":"HERE","item":{"title":"%s"},"quantity":%d,
                 "itemPrice":{"priceValue":%d},"appliedDiscounts":%s,"optionChoices":[]}
                """.formatted(title, quantity, price, discounts);
    }

    @Test
    void 옵션_그룹이_빠지면_잘못된_연결_코드를_만들지_않는다() {
        String missingGroup = order("HERE").replace("\"option\":{\"title\":\"온도\"}", "\"option\":null");
        assertThatThrownBy(() -> client.toPosOrder(json.readTree(missingGroup)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 줄_할인은_부호와_관계없이_할인액으로_받는다() {
        // 결제액을 9,000 − 300 = 8,700 으로 맞춰 주문 전체 할인 분배(#449)가 끼어들지 않게 한다
        String base = order("HERE").replace("\"totalAmount\":8500", "\"totalAmount\":8700");
        String positive = base.replace("\"appliedDiscounts\":[]", "\"appliedDiscounts\":[{\"amount\":300}]");
        String negative = base.replace("\"appliedDiscounts\":[]", "\"appliedDiscounts\":[{\"amount\":-300}]");

        assertThat(client.toPosOrder(json.readTree(positive)).items().getFirst().discountAmount()).isEqualByComparingTo("300");
        assertThat(client.toPosOrder(json.readTree(negative)).items().getFirst().discountAmount()).isEqualByComparingTo("300");
    }

    @Test
    void 바꾸지_못한_주문만_건너뛰고_나머지는_돌려준다() {
        String empty = """
                {"id":"O-2","orderState":"CANCELLED","createdAt":"2026-12-01T03:00:00Z",
                 "updatedAt":"2026-12-01T03:01:00Z","chargePrice":{"totalAmount":0,"discountAmount":0},"lineItems":[]}
                """;
        String badTime = order("HERE").replace("\"O-1\"", "\"O-3\"").replace("2026-12-01T03:00:00Z", "어제");
        String body = "{\"resultType\":\"SUCCESS\",\"success\":{\"items\":[" + order("HERE") + "," + empty + "," + badTime
                + "],\"cursor\":\"c-2\"}}";

        var page = client.parse("42", body.getBytes(StandardCharsets.UTF_8));

        assertThat(page.orders()).extracting(PosOrder::externalOrderId).containsExactly("O-1");
        assertThat(page.invalidOrderIds()).containsExactly("O-2", "O-3");
        assertThat(page.nextCursor()).isEqualTo("c-2");
    }

    @Test
    void 응답_모양이_틀리면_페이지_전체를_실패로_본다() {
        String body = "{\"resultType\":\"SUCCESS\",\"success\":{\"items\":{},\"cursor\":null}}";
        assertThatThrownBy(() -> client.parse("42", body.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class);
    }

    private static String order(String dining) {
        return """
                {"id":"O-1","orderState":"COMPLETED","createdAt":"2026-12-01T03:00:00Z",
                 "updatedAt":"2026-12-01T03:01:00Z","chargePrice":{"totalAmount":8500,"discountAmount":-500},
                 "lineItems":[%s]}
                """.formatted(line(dining));
    }

    private static String line(String dining) {
        return """
                {"diningOption":"%s","item":{"title":"아메리카노"},"quantity":2,
                 "itemPrice":{"priceValue":4500},"appliedDiscounts":[],
                 "optionChoices":[{"title":"ICE","quantity":1,"priceValue":0,"option":{"title":"온도"}}]}
                """.formatted(dining);
    }
}
