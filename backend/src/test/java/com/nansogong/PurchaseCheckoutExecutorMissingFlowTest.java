package com.nansogong;

import com.nansogong.service.PurchaseExecutorClient;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실행기 주소(EXECUTOR_BASE_URL)가 비어 있으면 [주문서 만들기]를 503 으로 거절하고 아무것도 바꾸지 않는다 (#408 리뷰 2).
 * 실행기 배치(#467) 전 dev 가 이 상태다. 받아 두면 발주가 REQUESTED 로 빠져 20분 뒤에야 돌아온다.
 * 부모의 가짜 실행기 주소 설정을 덮을 수 없어(@DynamicPropertySource 는 부모 것이 나중에 적용된다) configured() 만 바꾼다.
 */
class PurchaseCheckoutExecutorMissingFlowTest extends PurchaseCheckoutTestBase {

    @MockitoSpyBean PurchaseExecutorClient executorClient;

    @Test
    void 실행기_주소가_없으면_503_이고_주문_대기는_그대로다() throws Exception {
        doReturn(false).when(executorClient).configured();
        connectSaebyeok();
        long queueId = saebyeokQueue();
        int sentBefore = EXECUTOR.received.size();

        user(post(orders + "/" + queueId + "/checkouts"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("EXECUTOR_NOT_CONFIGURED"));

        assertThat(orderStatus(queueId)).isEqualTo("READY_TO_SEND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution WHERE purchase_order_id = ?", Long.class, queueId)).isZero();
        assertThat(EXECUTOR.received).hasSize(sentBefore);
    }
}
