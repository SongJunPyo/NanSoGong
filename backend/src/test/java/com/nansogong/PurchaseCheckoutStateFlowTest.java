package com.nansogong;

import com.nansogong.dto.PurchaseCheckoutExecution;
import com.nansogong.model.ExecutionStatus;
import com.nansogong.service.ApprovalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 주문서 실행 기록 · 발주 상태 (#408 Task 3 · 4). API 를 거치지 않고 서비스를 직접 부른다.
 */
class PurchaseCheckoutStateFlowTest extends PurchaseCheckoutTestBase {

    @Autowired ApprovalService approvalService;

    // ---- 실행 기록 (Task 3) ----

    @Test
    void 같은_키로_두_번_만들어도_주문서_실행은_하나이고_RUNNING_으로_시작한다() throws Exception {
        long queueId = saebyeokQueue();
        Long approvalId = firstApproval(queueId);
        String key = "PURCHASE_CHECKOUT:" + queueId + ":1";
        Long first = tx.execute(s -> approvalService.createPurchaseCheckout(storeId, approvalId, queueId, key, Map.of("memberId", memberId)));
        Long second = tx.execute(s -> approvalService.createPurchaseCheckout(storeId, approvalId, queueId, key, Map.of("memberId", memberId)));

        assertThat(second).isEqualTo(first);
        Map<String, Object> row = jdbc.queryForMap("SELECT operation, exec_status, executed_at, runtime_context::text AS ctx FROM execution WHERE execution_id = ?", first);
        assertThat(row.get("operation")).isEqualTo("PURCHASE_CHECKOUT");
        assertThat(row.get("exec_status")).isEqualTo("RUNNING");
        assertThat(row.get("executed_at")).isNotNull();
        assertThat((String) row.get("ctx")).contains("\"commands\": []");
        assertThat(approvalService.purchaseCheckoutCount(storeId, queueId)).isEqualTo(1);
        assertThat(approvalService.latestPurchaseCheckout(storeId, queueId)).get().extracting(PurchaseCheckoutExecution::executionId).isEqualTo(first);
    }

    @Test
    void 잠근_채로_바꾼_주문서_실행은_주문서_번호로_찾고_다른_매장에서는_안_찾힌다() throws Exception {
        long queueId = saebyeokQueue();
        Long id = create(queueId);

        PurchaseCheckoutExecution changed = approvalService.updatePurchaseCheckout(id, current -> new ApprovalService.CheckoutChange(
                Map.of("commands", List.of(), "payment", Map.of("state", "AWAITING")), ExecutionStatus.SUCCEEDED,
                Map.of("checkoutId", "CHK-1"), "CHK-1", null));

        assertThat(changed.status()).isEqualTo(ExecutionStatus.SUCCEEDED);
        assertThat(approvalService.purchaseCheckoutByCheckoutId(storeId, "CHK-1")).get()
                .extracting(PurchaseCheckoutExecution::executionId).isEqualTo(id);
        assertThat(approvalService.purchaseCheckoutByCheckoutId(storeId + 99999, "CHK-1")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT external_ref FROM execution WHERE execution_id = ?", String.class, id)).isEqualTo("CHK-1");
    }

    @Test
    void 할_일이_있는_주문서_실행은_만드는_중과_결제_기다림뿐이다() throws Exception {
        long running = create(saebyeokQueue());
        long awaiting = create(approveMall(syrupId, "hanbaguni", "H-1", "OPT-1", "기본"));
        approvalService.updatePurchaseCheckout(awaiting, c -> new ApprovalService.CheckoutChange(
                Map.of("commands", List.of(), "payment", Map.of("state", "AWAITING")), ExecutionStatus.SUCCEEDED, Map.of("checkoutId", "CHK-A"), "CHK-A", null));

        List<Long> due = approvalService.purchaseCheckoutsNeedingWork(Instant.now(), 100);

        assertThat(due).contains(running, awaiting);
        approvalService.updatePurchaseCheckout(awaiting, c -> new ApprovalService.CheckoutChange(
                Map.of("commands", List.of(), "payment", Map.of("state", "PAID")), null, null, null, null));
        approvalService.updatePurchaseCheckout(running, c -> new ApprovalService.CheckoutChange(null, ExecutionStatus.FAILED, null, null, "실패"));
        assertThat(approvalService.purchaseCheckoutsNeedingWork(Instant.now(), 100)).doesNotContain(running, awaiting);
    }

    // ---- 도우미 ----

    private Long create(long queueId) {
        Long approvalId = firstApproval(queueId);
        return tx.execute(s -> approvalService.createPurchaseCheckout(storeId, approvalId, queueId,
                "PURCHASE_CHECKOUT:" + queueId + ":1", Map.of("memberId", memberId)));
    }

    private Long firstApproval(long queueId) {
        return jdbc.queryForObject("SELECT approval_id FROM purchase_order_item WHERE purchase_order_id = ? ORDER BY purchase_order_item_id LIMIT 1",
                Long.class, queueId);
    }
}
