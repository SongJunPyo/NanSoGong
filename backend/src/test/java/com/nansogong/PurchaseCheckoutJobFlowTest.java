package com.nansogong;

import com.nansogong.service.PurchaseCheckoutService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 주문서 30초 작업 (#408, 설계 7): 다시 보내기 · 만료 전 한 번 더 · 명령 만료 · 주문서 만료 뒤 마지막 확인.
 * 스케줄은 꺼 두고 runDue(now) 를 직접 부른다.
 */
class PurchaseCheckoutJobFlowTest extends PurchaseCheckoutTestBase {

    @Autowired PurchaseCheckoutService checkoutService;

    @Test
    void 못_보낸_명령은_다음_회차에_다시_보내고_받으면_AI_작업을_시작한다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();
        EXECUTOR.respond(500);
        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());

        checkoutService.runDue(Instant.now());

        // 다른 테스트 매장의 실행도 같은 작업이 처리하므로 이 매장 명령만 본다
        var mine = receivedFor(storeId);
        assertThat(mine).hasSize(2);
        assertThat(mine.get(1).body()).isEqualTo(mine.get(0).body());   // 같은 명령 그대로
        assertThat(mine.get(1).token()).isEqualTo(mine.get(0).token());  // 같은 토큰 (실행기 · 워커가 한 토큰을 쓴다)
        assertThat((String) read(ctx(queueId), "$.commands[0].dispatch")).isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ? AND job_type = 'PURCHASE_EXECUTE'", Integer.class, storeId)).isEqualTo(1);
    }

    @Test
    void 받았는데_결과가_없으면_만료_1분_전에_같은_명령을_한_번만_더_보낸다() throws Exception {
        Sent sent = checkout();
        Instant expiresAt = OffsetDateTime.parse(sent.command().get("expiresAt").asString()).toInstant();

        checkoutService.runDue(expiresAt.minusSeconds(30));
        checkoutService.runDue(expiresAt.minusSeconds(20));

        var mine = receivedFor(storeId);
        assertThat(mine).hasSize(2);
        assertThat(JSON.readTree(mine.get(1).body()).get("commandId").asString()).isEqualTo(sent.command().get("commandId").asString());
    }

    @Test
    void 결과_없이_토큰까지_끝나면_명령을_만료로_보고_주문_대기로_되돌리고_늦은_다른_결과는_409() throws Exception {
        Sent sent = checkout();
        Instant expiresAt = OffsetDateTime.parse(sent.command().get("expiresAt").asString()).toInstant();

        checkoutService.runDue(expiresAt.plusSeconds(11 * 60));

        assertThat(orderStatus(sent.queueId())).isEqualTo("READY_TO_SEND");
        assertThat(jdbc.queryForObject("SELECT exec_status FROM execution WHERE purchase_order_id = ?", String.class, sent.queueId())).isEqualTo("FAILED");
        assertThat((String) read(ctx(sent.queueId()), "$.commands[0].result.errorCode")).isEqualTo("EXPIRED");
        // 실행기가 늦게 다른 결과를 보내면 409, 같은 결과(만료)면 200
        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESULT_CONFLICT"));
        result(sent, failure(sent, "FAILED", "EXPIRED")).andExpect(status().isOk());
    }

    @Test
    void 주문서가_만료되면_마지막으로_결제를_확인하고_결제가_없으면_주문_대기로_되돌린다() throws Exception {
        Sent sent = checkout();
        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isOk());
        Instant checkoutExpiresAt = Instant.parse(jdbc.queryForObject(
                "SELECT to_char(((result_summary->>'checkoutExpiresAt')::timestamptz) AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM execution WHERE purchase_order_id = ?",
                String.class, sent.queueId()));

        checkoutService.runDue(checkoutExpiresAt.plusSeconds(5));

        Sent list = lastSent(sent.queueId());
        assertThat(list.command().get("type").asString()).isEqualTo("LIST_ORDERS");
        result(list, resultOf(list, "SUCCEEDED", null, java.util.Map.of("orders", java.util.List.of()))).andExpect(status().isOk());
        assertThat(orderStatus(sent.queueId())).isEqualTo("READY_TO_SEND");
        assertThat((String) read(ctx(sent.queueId()), "$.payment.state")).isEqualTo("EXPIRED");
    }

    @Test
    void 주문서_만료_뒤_마지막_확인에서_결제가_있으면_PAID_로_기록한다() throws Exception {
        Sent sent = checkout();
        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isOk());

        checkoutService.runDue(Instant.now().plusSeconds(31 * 60));

        Sent list = lastSent(sent.queueId());
        result(list, paidResult(list, "CK-" + sent.queueId(), 428000)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT payment_status FROM purchase_order WHERE purchase_order_id = ?", String.class, sent.queueId())).isEqualTo("PAID");
        assertThat(orderStatus(sent.queueId())).isEqualTo("REQUESTED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void 마지막_결제_확인이_실패하면_10분_간격으로_세_번까지_다시_확인하고_되돌리지_않는다() throws Exception {
        Sent sent = checkout();
        Map<String, Object> made = checkoutResult(sent, 428000, null);
        // 주문서가 곧 만료되게 해서 실제 시각 기준(lastCheckedAt)으로 간격을 본다
        ((Map<String, Object>) made.get("data")).put("checkoutExpiresAt", OffsetDateTime.now(KST).plusSeconds(1).withNano(0).toString());
        result(sent, made).andExpect(status().isOk());

        checkoutService.runDue(Instant.now().plusSeconds(5));
        assertThat(listOrdersSent()).isEqualTo(1);
        for (int i = 0; i < 2; i++) {
            Sent list = lastSent(sent.queueId());
            result(list, failure(list, "FAILED", "LOOKUP_ERROR")).andExpect(status().isOk());
            // 주문 내역을 읽지 못했을 뿐이라 결제됐을 수 있다 → 되돌리지 않는다
            assertThat(orderStatus(sent.queueId())).isEqualTo("REQUESTED");
            assertThat((String) read(ctx(sent.queueId()), "$.payment.state")).isEqualTo("AWAITING");

            // 바로 다시 보내지 않는다 (실행기는 조회 오류 · 로그인 필요를 바로 답한다 → 사장님이 다시 연결할 시간을 둔다)
            Instant checkedAt = OffsetDateTime.parse((String) read(ctx(sent.queueId()), "$.payment.lastCheckedAt")).toInstant();
            checkoutService.runDue(checkedAt.plus(Duration.ofMinutes(9)));
            assertThat(listOrdersSent()).isEqualTo(i + 1);
            checkoutService.runDue(checkedAt.plus(Duration.ofMinutes(10)));
            assertThat(listOrdersSent()).isEqualTo(i + 2);
        }
        Sent third = lastSent(sent.queueId());
        result(third, failure(third, "NEEDS_AUTH", "SESSION_EXPIRED")).andExpect(status().isOk());

        // 세 번 실패하면 주문 대기로 되돌리고 안내한다
        assertThat(orderStatus(sent.queueId())).isEqualTo("READY_TO_SEND");
        assertThat((String) read(ctx(sent.queueId()), "$.payment.state")).isEqualTo("EXPIRED");
        assertThat(listOrdersSent()).isEqualTo(3);
    }

    private long listOrdersSent() {
        return receivedFor(storeId).stream().filter(r -> JSON.readTree(r.body()).get("type").asString().equals("LIST_ORDERS")).count();
    }
}
