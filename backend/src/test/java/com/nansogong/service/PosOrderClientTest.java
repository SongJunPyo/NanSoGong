package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PosOrder;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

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
    void 옵션_그룹이_빠지면_잘못된_연결_코드를_만들지_않는다() {
        String missingGroup = order("HERE").replace("\"option\":{\"title\":\"온도\"}", "\"option\":null");
        assertThatThrownBy(() -> client.toPosOrder(json.readTree(missingGroup)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 줄_할인은_부호와_관계없이_할인액으로_받는다() {
        String positive = order("HERE").replace("\"appliedDiscounts\":[]", "\"appliedDiscounts\":[{\"amount\":300}]");
        String negative = order("HERE").replace("\"appliedDiscounts\":[]", "\"appliedDiscounts\":[{\"amount\":-300}]");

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
