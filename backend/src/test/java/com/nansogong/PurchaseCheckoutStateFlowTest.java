package com.nansogong;

import com.nansogong.dto.PurchaseCheckoutExecution;
import com.nansogong.dto.PurchaseCheckoutLine;
import com.nansogong.service.PurchaseOrderService;
import com.nansogong.model.ExecutionStatus;
import com.nansogong.service.ApprovalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 주문서 실행 기록 · 발주 상태 (#408 Task 3 · 4). API 를 거치지 않고 서비스를 직접 부른다.
 */
class PurchaseCheckoutStateFlowTest extends PurchaseCheckoutTestBase {

    @Autowired ApprovalService approvalService;
    @Autowired PurchaseOrderService purchaseOrderService;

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

    // ---- 발주 상태 (Task 4) ----

    @Test
    void 주문서를_시작하면_발주가_REQUESTED_가_되고_명령_줄을_주며_새_승인은_새_주문_대기로_간다() throws Exception {
        long queueId = saebyeokQueue();

        List<PurchaseCheckoutLine> lines = tx.execute(s -> purchaseOrderService.beginCheckout(storeId, queueId, LocalDate.now(KST)));

        assertThat(orderStatus(queueId)).isEqualTo("REQUESTED");
        assertThat(lines).hasSize(2);
        PurchaseCheckoutLine milk = lines.stream().filter(l -> l.itemId().equals(milkId)).findFirst().orElseThrow();
        assertThat(milk.productRef()).isEqualTo("B-3101");
        assertThat(milk.optionId()).isEqualTo("OPT-B");
        assertThat(milk.optionName()).isEqualTo("기본");
        assertThat(milk.qty()).isEqualTo(9);
        assertThat(milk.sellerName()).isEqualTo("새벽곳간");
        assertThat(milk.deliverBy()).isEqualTo(arrival);
        assertThat(milk.approvalId()).isNotNull();
        // 주문서를 만드는 동안 같은 쇼핑몰 승인은 새 주문 대기로
        long next = approveMall(syrupId, "saebyeok", "B-7001", "OPT-C", "기본");
        assertThat(next).isNotEqualTo(queueId);
        // 만드는 중에는 품목을 뺄 수 없다
        user(post(orders + "/" + queueId + "/lines/" + lineOf(queueId, milkId) + "/removal")).andExpect(status().isConflict());
    }

    @Test
    void 옵션_이름이_없는_줄이_있으면_주문서를_시작하지_않는다() throws Exception {
        long queueId = saebyeokQueue();
        jdbc.update("UPDATE purchase_order_item SET product_options = '{\"optionId\":\"OPT-B\"}'::jsonb WHERE purchase_order_id = ? AND item_id = ?", queueId, milkId);

        assertThatThrownBy(() -> tx.execute(s -> purchaseOrderService.beginCheckout(storeId, queueId, LocalDate.now(KST))))
                .hasMessageContaining("다시 발주 신청");
        assertThat(orderStatus(queueId)).isEqualTo("READY_TO_SEND");
    }

    @Test
    void 열린_주문_대기가_없으면_되돌리기는_READY_TO_SEND_로_돌린다() throws Exception {
        long queueId = saebyeokQueue();
        tx.execute(s -> purchaseOrderService.beginCheckout(storeId, queueId, LocalDate.now(KST)));

        tx.executeWithoutResult(s -> purchaseOrderService.reopenQueue(storeId, queueId, "주문서를 만들지 못함", Instant.now()));

        assertThat(orderStatus(queueId)).isEqualTo("READY_TO_SEND");
        // 이미 되돌린 발주를 다시 되돌려도 그대로
        tx.executeWithoutResult(s -> purchaseOrderService.reopenQueue(storeId, queueId, "다시", Instant.now()));
        assertThat(orderStatus(queueId)).isEqualTo("READY_TO_SEND");
    }

    @Test
    void 그사이_새_주문_대기가_생겼으면_줄을_옮기고_되돌리는_발주는_취소한다() throws Exception {
        long queueId = saebyeokQueue();
        tx.execute(s -> purchaseOrderService.beginCheckout(storeId, queueId, LocalDate.now(KST)));
        long next = approveMall(syrupId, "saebyeok", "B-7001", "OPT-C", "기본");   // 2 × 10,000 + 3,000

        tx.executeWithoutResult(s -> purchaseOrderService.reopenQueue(storeId, queueId, "주문서가 만료됨", Instant.now()));

        assertThat(orderStatus(queueId)).isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order_item WHERE purchase_order_id = ?", Integer.class, next)).isEqualTo(3);
        Map<String, Object> amounts = jdbc.queryForMap("SELECT subtotal, shipping_fee, total_amount, status FROM purchase_order WHERE purchase_order_id = ?", next);
        assertThat((BigDecimal) amounts.get("subtotal")).isEqualByComparingTo("445000");      // 225,000 + 200,000 + 20,000
        assertThat((BigDecimal) amounts.get("shipping_fee")).isEqualByComparingTo("9000");
        assertThat((BigDecimal) amounts.get("total_amount")).isEqualByComparingTo("454000");
        assertThat(amounts.get("status")).isEqualTo("READY_TO_SEND");
    }

    @Test
    void 주문서에서_빠진_줄을_닫으면_금액을_다시_정한다() throws Exception {
        long queueId = saebyeokQueue();
        tx.execute(s -> purchaseOrderService.beginCheckout(storeId, queueId, LocalDate.now(KST)));
        long beanLine = lineOf(queueId, beanId);

        tx.executeWithoutResult(s -> purchaseOrderService.closeExcludedLines(storeId, queueId, List.of(beanLine), "품절로 주문서에서 빠짐", Instant.now()));

        assertThat(jdbc.queryForObject("SELECT line_status FROM purchase_order_item WHERE purchase_order_item_id = ?", String.class, beanLine))
                .isEqualTo("CLOSED_REMAINING");
        assertThat(jdbc.queryForObject("SELECT total_amount FROM purchase_order WHERE purchase_order_id = ?", BigDecimal.class, queueId))
                .isEqualByComparingTo("228000");
        assertThat(orderStatus(queueId)).isEqualTo("REQUESTED");
    }

    @Test
    void 결제를_확인하면_금액_시각_주문번호를_함께_남기고_두_번_불러도_한_번이다() throws Exception {
        long queueId = saebyeokQueue();
        tx.execute(s -> purchaseOrderService.beginCheckout(storeId, queueId, LocalDate.now(KST)));
        Instant paidAt = Instant.parse("2026-12-07T03:00:00Z");

        tx.executeWithoutResult(s -> purchaseOrderService.markCheckoutPaid(storeId, queueId, new BigDecimal("428000"), paidAt, "ORD-1", paidAt.minusSeconds(60)));
        tx.executeWithoutResult(s -> purchaseOrderService.markCheckoutPaid(storeId, queueId, new BigDecimal("1"), paidAt.plusSeconds(5), "ORD-2", paidAt));

        Map<String, Object> row = jdbc.queryForMap("SELECT payment_status, paid_amount, paid_at, external_order_ref, status FROM purchase_order WHERE purchase_order_id = ?", queueId);
        assertThat(row.get("payment_status")).isEqualTo("PAID");
        assertThat((BigDecimal) row.get("paid_amount")).isEqualByComparingTo("428000");
        assertThat(row.get("external_order_ref")).isEqualTo("ORD-1");
        assertThat(row.get("paid_at")).isNotNull();
        assertThat(row.get("status")).isEqualTo("REQUESTED");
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
