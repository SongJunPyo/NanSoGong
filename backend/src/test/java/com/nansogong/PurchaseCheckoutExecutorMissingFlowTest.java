package com.nansogong;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실행기 주소(EXECUTOR_BASE_URL)가 비어 있으면 [주문서 만들기]를 503 으로 거절하고 아무것도 바꾸지 않는다 (#408 리뷰 2).
 * 실행기 배치(#467) 전 dev 가 이 상태다. 받아 두면 발주가 REQUESTED 로 빠져 20분 뒤에야 돌아온다.
 * 설정이 달라 Spring 문맥을 따로 띄운다.
 */
class PurchaseCheckoutExecutorMissingFlowTest extends PurchaseCheckoutTestBase {

    @DynamicPropertySource
    static void noExecutor(DynamicPropertyRegistry registry) {
        registry.add("app.purchase.executor-base-url", () -> "");
    }

    @Test
    void 실행기_주소가_없으면_503_이고_주문_대기는_그대로다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();

        user(post(orders + "/" + queueId + "/checkouts"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("EXECUTOR_NOT_CONFIGURED"));

        assertThat(orderStatus(queueId)).isEqualTo("READY_TO_SEND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution WHERE purchase_order_id = ?", Long.class, queueId)).isZero();
        assertThat(EXECUTOR.received).isEmpty();
    }
}
