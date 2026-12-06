package com.nansogong.service;

import com.nansogong.dto.PosPayment;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class PosPaymentClientTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void 카드_결제를_결제_기록으로_바꾸고_시간대_없는_시각은_한국_시간으로_읽는다() {
        PosPayment p = parse("""
                {"id":"640","orderId":"620","state":"APPROVED","sourceType":"CARD","paymentMethod":"CARD_NFC","amount":32500,
                 "approvedAt":"2026-12-05T14:00:00","cardDetails":{"cardBrand":"신한카드"},"createdAt":"2026-12-05T14:00:00"}
                """).orElseThrow();

        assertThat(p.externalPaymentId()).isEqualTo("640");
        assertThat(p.externalOrderId()).isEqualTo("620");
        assertThat(p.method()).isEqualTo("CARD");
        assertThat(p.cardCompany()).isEqualTo("신한카드");
        assertThat(p.amount()).isEqualByComparingTo("32500");
        assertThat(p.approvedAt()).isEqualTo(Instant.parse("2026-12-05T05:00:00Z"));
        assertThat(p.status()).isEqualTo("APPROVED");
        assertThat(p.canceledAt()).isNull();
    }

    @Test
    void 결제_수단과_취소를_바꾼다() {
        assertThat(parse(payment("CASH", "APPROVED", "")).orElseThrow().method()).isEqualTo("CASH");
        assertThat(parse(payment("BARCODE", "APPROVED", "")).orElseThrow().method()).isEqualTo("EASY_PAY");
        assertThat(parse(payment("PREPAID_VALUE", "APPROVED", "")).orElseThrow().method()).isEqualTo("OTHER");

        PosPayment canceled = parse(payment("CASH", "CANCELLED", ",\"cancelledAt\":\"2026-12-05T01:00:00Z\"")).orElseThrow();
        assertThat(canceled.status()).isEqualTo("CANCELED");
        assertThat(canceled.canceledAt()).isEqualTo(Instant.parse("2026-12-05T01:00:00Z"));
        assertThat(canceled.cardCompany()).isNull();
    }

    @Test
    void 상태를_모르거나_값이_빠지면_건너뛴다() {
        assertThat(parse(payment("CASH", "UNDEFINED", ""))).isEmpty();
        assertThat(parse(payment("CASH", "APPROVED", "").replace("\"amount\":3200,", ""))).isEmpty();
        assertThat(parse(payment("CASH", "APPROVED", "").replace("\"orderId\":\"620\",", ""))).isEmpty();
        assertThat(parse(payment("CASH", "CANCELLED", ""))).isPresent();   // 취소 시각이 없으면 수정 시각을 쓴다
    }

    private Optional<PosPayment> parse(String body) {
        return PosPaymentClient.toPayment(json.readTree(body));
    }

    private static String payment(String sourceType, String state, String extra) {
        return ("{\"id\":\"640\",\"orderId\":\"620\",\"state\":\"%s\",\"sourceType\":\"%s\",\"amount\":3200,"
                + "\"approvedAt\":\"2026-12-05T00:00:00Z\",\"updatedAt\":\"2026-12-05T02:00:00Z\"%s}").formatted(state, sourceType, extra);
    }
}
