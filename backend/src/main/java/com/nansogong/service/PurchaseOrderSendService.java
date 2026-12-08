package com.nansogong.service;

import com.nansogong.dto.ApprovalExecution;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchaseOrderSendResponse;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.dto.PurchaseSuggestStartRequest;
import com.nansogong.model.ExecutionStatus;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 승인한 발주를 연동 거래처(API)에 보내고 결과를 발주 · 실행 상태로 남긴다 (#408, 구현-3-11 · 6-5 · 6-6, UF-13 · UF-20).
 * 쿠폰 POS 반영(CouponPosSyncService)과 같은 모양이다. 쇼핑몰(BROWSER) 발주는 실행기 쪽(#408 PR 2)이 보낸다.
 * <ul>
 *   <li>보내기: PENDING 실행을 잡아 RUNNING 으로 커밋 → 보내기 직전 대조 → 거래처에 전송(Idempotency-Key = 실행 키) → 결과는 다른 트랜잭션에서 반영.
 *       외부 호출 동안 DB 를 잠그지 않는다</li>
 *   <li>보내기 직전 대조: 실행 요청에 담긴 승인 범위와 거래처의 지금 상품을 비교한다 (상품 · 재고 · 판매자 · 단가 · 도착일 · 총액).
 *       다르면 보내지 않고 발주를 취소한 뒤 같은 품목으로 발주 추천을 다시 시작한다 (새 버전 → 다시 승인, #408 정할 것 7).
 *       거래처 상품을 확인하지 못했으면 보내지 않고 다시 시도할 수 있는 실패</li>
 *   <li>결과: 접수 → 발주 ACCEPTED · 실행 SUCCEEDED / 일부 접수 → 거절 줄 REJECTED · 실행 PARTIALLY_SUCCEEDED / 품절 → 발주 취소 · 다시 추천 /
 *       그 밖의 거절 → 실행 FAILED (발주는 보내기 전 그대로, 사장님이 취소) / 시간 초과 · 연결 끊김 · 5xx → 실행 CHECKING · 발주 NEEDS_CHECK</li>
 *   <li>CHECKING 은 1분 간격으로 같은 키로 거래처에 조회한다. <b>확인 전에는 다시 보내지 않는다</b>. MAX_CHECKS 번 조회해도 모르면 자동 확인을 멈추고
 *       사장님이 거래처에 확인한 결과를 정한다(resolution). 보내는 중 서버가 멈춘 RUNNING 도 실패가 아니라 CHECKING 이다 (주문이 나갔을 수 있다)</li>
 *   <li>결과 반영은 실행 행을 잠근 뒤 아직 RUNNING · CHECKING 일 때만 하고, 같은 트랜잭션에서 발주를 바꾼다</li>
 * </ul>
 */
@Slf4j
@Service
public class PurchaseOrderSendService {

    static final int BATCH = 20;                                 // 한 회차에 보내기 · 확인 각각 최대 수
    static final int MAX_CHECKS = 10;                            // CHECKING 조회 최대 횟수 (1분 간격 → 약 10분)
    static final Duration CHECK_INTERVAL = Duration.ofMinutes(1);
    /**
     * 한 회차에 새 일을 잡는 시간 상한 (#411 리뷰: 작업 잠금 12분을 넘지 않게). 보내기 · 확인 모두 한 건씩 잡아 바로 처리하고,
     * 이 시간이 지나면 더 잡지 않는다. 한 건 최대 ≈ 상품 확인 13초 + 전송 13초 + 다시 추천 시작 13초 → 회차 최대 ≈ 8분 + 40초 < 12분
     */
    static final Duration RUN_BUDGET = Duration.ofMinutes(8);
    /** RUNNING 인 채로 이만큼 지나면 서버가 멈춘 것으로 본다. 한 건씩 잡아 바로 처리하므로 RUNNING 은 한 건 처리 시간(1분 미만)만 간다 */
    static final Duration STUCK_RUNNING = Duration.ofMinutes(15);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final PurchaseOrderChannel CHANNEL = PurchaseOrderChannel.API;

    static final String LOOKUP_FAILED = "거래처 상품을 확인하지 못해 주문하지 않았어요. 잠시 뒤 다시 시도해 주세요";
    static final String SEND_ERROR = "주문을 보내기 전에 문제가 생겨 보내지 않았어요. 잠시 뒤 다시 시도해 주세요";
    static final String UNKNOWN = "거래처 응답을 받지 못해 주문 결과를 확인하고 있어요. 확인 전에는 다시 보내지 않아요";
    static final String MANUAL_CHECK = "거래처에서 주문 결과를 확인하지 못했어요. 거래처에 주문이 들어갔는지 직접 확인한 뒤 결과를 알려 주세요";
    static final String NOT_SENDABLE = "보낼 수 있는 상태의 발주가 아니라 보내지 않았어요";
    static final String UNREADABLE = "보낼 내용을 읽을 수 없어 보내지 않았어요. 발주를 취소하고 새로 추천받아 주세요";
    static final String TEMPORARY = "거래처가 지금 주문을 받지 못해 보내지 않았어요. 잠시 뒤 다시 보내 주세요";

    private final ApprovalService approvalService;               // 실행 행은 에이전트 · 승인 쪽 service 로만
    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseProductLookupService purchaseProductLookupService;
    private final PurchaseSupplierOrderClient supplierOrderClient;
    private final PurchaseSuggestService purchaseSuggestService;
    private final StoreService storeService;
    private final TransactionTemplate tx;

    public PurchaseOrderSendService(ApprovalService approvalService, PurchaseOrderService purchaseOrderService,
                                    PurchaseProductLookupService purchaseProductLookupService, PurchaseSupplierOrderClient supplierOrderClient,
                                    PurchaseSuggestService purchaseSuggestService, StoreService storeService,
                                    PlatformTransactionManager transactionManager) {
        this.approvalService = approvalService;
        this.purchaseOrderService = purchaseOrderService;
        this.purchaseProductLookupService = purchaseProductLookupService;
        this.supplierOrderClient = supplierOrderClient;
        this.purchaseSuggestService = purchaseSuggestService;
        this.storeService = storeService;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 한 회차: 보낼 발주를 보내고, 결과를 모르는 발주를 확인한다. @return 처리한 실행 수 */
    public int runOnce(Instant now) {
        long deadline = System.nanoTime() + RUN_BUDGET.toNanos();
        return send(now, deadline) + check(now, deadline);
    }

    // ---- 보내기 ----

    /** 실행 요청(execution.request_body)의 한 줄. PurchaseApprovalService.sendRequest 가 만든다 */
    record SendItem(Long itemId, String sku, int qty, String sellerName, BigDecimal unitPrice, BigDecimal shippingFee, LocalDate deliverBy) {}

    record SendRequest(Long purchaseOrderId, List<SendItem> items, BigDecimal maxTotalAmount) {}

    /** 한 건씩 잡아(RUNNING 커밋) 바로 보낸다. 미리 여러 건을 잡아 두면 뒤의 건이 오래 RUNNING 으로 남아 멈춘 실행처럼 보인다 */
    int send(Instant now, long deadline) {
        int handled = 0;
        while (handled < BATCH && System.nanoTime() < deadline) {
            List<ApprovalExecution> picked = approvalService.claimPurchaseOrderSends(CHANNEL, 1, now);
            if (picked.isEmpty()) break;
            sendOne(picked.get(0), now);
            handled++;
        }
        return handled;
    }

    private void sendOne(ApprovalExecution task, Instant now) {
        boolean posted = false;
        try {
            SendRequest request = requestOf(task);
            if (request == null) {
                approvalService.failExecution(task.executionId(), UNREADABLE, now, false);
                return;
            }
            if (purchaseOrderService.statusOf(task.storeId(), task.purchaseOrderId()) != PurchaseOrderStatus.READY_TO_SEND) {
                approvalService.failExecution(task.executionId(), NOT_SENDABLE, now, false);
                return;
            }
            PurchaseProductLookupService.SupplierProducts products = purchaseProductLookupService.supplierProductsNow();
            if (products == null) {
                approvalService.recordScopeCheck(task.executionId(), scopeCheck(now, List.of(), "LOOKUP_ERROR"));
                approvalService.failExecution(task.executionId(), LOOKUP_FAILED, now, true);
                return;
            }
            List<Map<String, Object>> issues = scopeIssues(request, products, LocalDate.ofInstant(now, KST));
            approvalService.recordScopeCheck(task.executionId(), scopeCheck(now, issues, null));
            if (!issues.isEmpty()) {
                String message = "승인한 뒤 거래처 조건이 바뀌어 주문하지 않고 발주를 취소했어요 (" + issues.get(0).get("message") + "). 새 추천안을 확인해 주세요";
                stopAndRegenerate(task, request, message, "승인 범위와 다름", now);
                return;
            }
            posted = true;   // 여기부터는 거래처에 주문이 들어갔을 수 있다
            PurchaseSupplierOrderClient.Result result = supplierOrderClient.send(task.idempotencyKey(),
                    request.items().stream().map(i -> new PurchaseSupplierOrderClient.Line(i.sku(), i.qty())).toList());
            apply(task, request, result, now);
        } catch (RuntimeException e) {
            log.warn("발주 보내기 처리 실패: executionId={} purchaseOrderId={} posted={}", task.executionId(), task.purchaseOrderId(), posted, e);
            try {
                if (posted) {
                    markUnknown(task, UNKNOWN);
                } else {
                    approvalService.failExecution(task.executionId(), SEND_ERROR, now, true);
                }
            } catch (RuntimeException again) {
                log.warn("발주 보내기 실패를 남기지 못함: executionId={}", task.executionId(), again);
            }
        }
    }

    /** 거래처 응답(보내기 · 조회)을 실행 · 발주에 반영한다 */
    private void apply(ApprovalExecution task, SendRequest request, PurchaseSupplierOrderClient.Result result, Instant now) {
        switch (result.outcome()) {
            case ACCEPTED -> accept(task, result, Map.of(), false, now);
            case PARTIALLY_ACCEPTED -> {
                Map<String, String> rejected = new LinkedHashMap<>();
                result.rejected().forEach(r -> rejected.put(r.sku(), r.reason() == null ? "UNKNOWN" : r.reason()));
                boolean noneAccepted = request.items().stream().allMatch(i -> rejected.containsKey(i.sku()));
                if (noneAccepted) {   // 하나도 접수되지 않았으면 품절과 같다
                    stopAndRegenerate(task, request, outOfStockMessage(), "거래처 거절", now);
                    return;
                }
                accept(task, result, rejected, true, now);
            }
            case OUT_OF_STOCK -> stopAndRegenerate(task, request, outOfStockMessage(), "거래처 품절", now);
            case TEMPORARY -> approvalService.failExecution(task.executionId(), TEMPORARY, now, true);
            case REJECTED -> approvalService.failExecution(task.executionId(),
                    "거래처가 주문을 받지 않았어요 (" + result.code() + "). 거래처에 확인하거나 발주를 취소해 주세요", now, false);
            case UNKNOWN, NOT_FOUND -> markUnknown(task, UNKNOWN);
        }
    }

    /**
     * 접수 · 일부 접수를 실행 → 발주 순서로 한 트랜잭션에서 반영한다. 발주가 그사이 다른 상태(예: 결과 확인 중 입고 확정)라 반영할 수 없으면
     * 둘 다 되돌리고 실행을 확인 중(CHECKING)으로 두어 사장님이 결과를 정하게 한다 (#411 리뷰 5: 실행만 성공으로 남지 않게)
     */
    private void accept(ApprovalExecution task, PurchaseSupplierOrderClient.Result result, Map<String, String> rejected, boolean partial, Instant now) {
        Boolean applied = tx.execute(s -> {
            boolean changed = partial
                    ? approvalService.partiallySucceedExecution(task.executionId(), result.supplierOrderId(), summary(result), now)
                    : approvalService.succeedExecution(task.executionId(), result.supplierOrderId(), summary(result), now);
            if (!changed) {
                return true;   // 다른 회차 · 서버가 이미 끝냈다
            }
            if (!purchaseOrderService.applySendAccepted(task.storeId(), task.purchaseOrderId(), result.supplierOrderId(), orderedAt(task, now),
                    result.expectedArrival(), rejected, now)) {
                s.setRollbackOnly();
                return false;
            }
            return true;
        });
        if (Boolean.FALSE.equals(applied)) {
            markUnknown(task, "거래처는 주문을 받았지만(주문번호 " + result.supplierOrderId() + ") 발주 상태가 바뀌어 반영하지 못했어요. "
                    + "발주를 확인한 뒤 결과를 알려 주세요");
        }
    }

    private static String outOfStockMessage() {
        return "거래처에 품절인 상품이 있어 주문이 들어가지 않았어요. 발주를 취소하고 새로 추천을 시작했어요. 새 추천안을 확인해 주세요";
    }

    /**
     * 주문이 들어가지 않은 것이 확실함 (범위 불일치 · 품절): 실행 FAILED(다시 보내도 같다) · 발주 취소(입고 예정에서 빠짐)를 한 트랜잭션에서,
     * 그다음 같은 품목으로 발주 추천을 다시 시작한다 (승인한 사장님 이름으로). 다시 시작하지 못해도 취소는 그대로 둔다
     */
    private void stopAndRegenerate(ApprovalExecution task, SendRequest request, String message, String cancelReason, Instant now) {
        Boolean stopped = tx.execute(s -> {
            if (!approvalService.failExecution(task.executionId(), message, now, false)) {
                return false;
            }
            purchaseOrderService.cancelUnsent(task.storeId(), task.purchaseOrderId(), cancelReason, now);
            return true;
        });
        if (!Boolean.TRUE.equals(stopped) || task.approvedBy() == null) {
            return;
        }
        List<Long> itemIds = request.items().stream().map(SendItem::itemId).distinct().sorted().toList();
        try {
            purchaseSuggestService.start(task.approvedBy(), task.storeId(), new PurchaseSuggestStartRequest(itemIds));
        } catch (RuntimeException e) {
            log.warn("발주 취소 뒤 다시 추천을 시작하지 못함: purchaseOrderId={} ({})", task.purchaseOrderId(), e.getClass().getSimpleName());
        }
    }

    private void markUnknown(ApprovalExecution task, String message) {
        tx.executeWithoutResult(s -> {
            if (approvalService.markExecutionChecking(task.executionId(), message)) {
                purchaseOrderService.markSendUnknown(task.storeId(), task.purchaseOrderId());
            }
        });
    }

    // ---- 결과 확인 (CHECKING) ----

    int check(Instant now, long deadline) {
        // 실행 → 발주 순서로 잠근다 (보내기 · 취소와 같은 순서)
        Integer stuck = tx.execute(s -> {
            List<ApprovalExecution> picked = approvalService.checkStuckPurchaseOrderSends(CHANNEL, now.minus(STUCK_RUNNING), BATCH, UNKNOWN);
            picked.forEach(task -> purchaseOrderService.markSendUnknown(task.storeId(), task.purchaseOrderId()));
            return picked.size();
        });
        int handled = 0;
        while (handled < BATCH && System.nanoTime() < deadline) {   // 한 건씩 잡아 조회 한 번으로 센 뒤 바로 조회한다
            List<ApprovalExecution> picked = approvalService.purchaseOrderSendsToCheck(CHANNEL, now.minus(CHECK_INTERVAL), MAX_CHECKS, 1, now);
            if (picked.isEmpty()) break;
            try {
                checkOne(picked.get(0), now);
            } catch (RuntimeException e) {
                log.warn("발주 결과 확인 실패: executionId={}", picked.get(0).executionId(), e);
            }
            handled++;
        }
        return (stuck == null ? 0 : stuck) + handled;
    }

    private void checkOne(ApprovalExecution task, Instant now) {
        PurchaseSupplierOrderClient.Result found = supplierOrderClient.find(task.idempotencyKey());
        if (found.outcome() == PurchaseSupplierOrderClient.Outcome.ACCEPTED || found.outcome() == PurchaseSupplierOrderClient.Outcome.PARTIALLY_ACCEPTED) {
            SendRequest request = requestOf(task);
            if (request != null) {
                apply(task, request, found, now);
                return;
            }
        }
        // 못 찾음 · 조회 실패: 다시 보내지 않고 다음 회차에 또 조회한다. 횟수를 다 썼으면 사장님에게 확인을 부탁한다
        if (task.checkCount() >= MAX_CHECKS) {
            approvalService.markExecutionChecking(task.executionId(), MANUAL_CHECK);
        }
    }

    // ---- 화면 (사장님) ----

    /** 이 발주의 보내기 상태. 승인 발주가 아니면(보내기 요청 없음) 404 */
    public PurchaseOrderSendResponse status(Long memberId, Long storeId, Long purchaseOrderId) {
        storeService.checkOwner(memberId, storeId);
        PurchaseOrderStatus orderStatus = purchaseOrderService.statusOf(storeId, purchaseOrderId);
        return view(orderStatus, execution(storeId, purchaseOrderId));
    }

    /** 다시 보내기: 다시 보내 볼 만한 실패(상품 확인 실패 등)만, 같은 실행 · 같은 키로 다음 회차에 보낸다. 보내기 전 발주가 아니거나 그런 실패가 아니면 409 */
    public PurchaseOrderSendResponse retry(Long memberId, Long storeId, Long purchaseOrderId) {
        storeService.checkOwner(memberId, storeId);
        return tx.execute(s -> {
            ApprovalExecution e = approvalService.retryPurchaseOrderSend(storeId, purchaseOrderId);   // 실행을 먼저 잠근다 (실행 → 발주)
            PurchaseOrderStatus orderStatus = purchaseOrderService.statusOf(storeId, purchaseOrderId);
            if (orderStatus != PurchaseOrderStatus.READY_TO_SEND) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "보내기 전 발주만 다시 보낼 수 있어요: " + orderStatus);
            }
            return view(orderStatus, e);
        });
    }

    /** 다시 확인: 결과를 모르는 주문의 자동 확인을 처음부터 다시 한다 (조회 횟수 0). 확인 중이 아니면 409 */
    public PurchaseOrderSendResponse recheck(Long memberId, Long storeId, Long purchaseOrderId) {
        storeService.checkOwner(memberId, storeId);
        return tx.execute(s -> {
            ApprovalExecution e = approvalService.recheckPurchaseOrderSend(storeId, purchaseOrderId, UNKNOWN);   // "직접 확인" 안내를 되돌린다
            return view(purchaseOrderService.statusOf(storeId, purchaseOrderId), e);
        });
    }

    /**
     * 결과 정하기 (UF-20): 결과를 모르는 주문을 사장님이 거래처에 확인한 결과로 끝낸다. 실행은 MANUALLY_CLOSED.
     * 주문이 들어갔으면 발주 REQUESTED(거래처 주문번호), 아니면 발주 취소. 확인 중(CHECKING)이 아니면 409
     */
    public PurchaseOrderSendResponse resolve(Long memberId, Long storeId, Long purchaseOrderId, boolean ordered, String externalOrderRef) {
        storeService.checkOwner(memberId, storeId);
        String ref = externalOrderRef == null || externalOrderRef.isBlank() ? null : externalOrderRef.strip();
        Instant now = Instant.now();
        return tx.execute(s -> {
            // 실행을 처음부터 잠그며 읽고(다른 매장 · 없으면 404, 작업이 그사이 끝냈으면 409) 그다음 발주를 잠근다 (#411 리뷰 1 · 3)
            ApprovalExecution e = approvalService.closePurchaseOrderSend(storeId, purchaseOrderId, ref,
                    ordered ? "사장님이 거래처에 주문이 들어간 것을 확인했어요" : "사장님이 거래처에 주문이 들어가지 않은 것을 확인해 발주를 취소했어요", now);
            if (ordered) {
                purchaseOrderService.markRequestedByOwner(storeId, purchaseOrderId, ref, e.executedAt() == null ? now : e.executedAt());
            } else {
                purchaseOrderService.cancelUnsent(storeId, purchaseOrderId, "주문 안 됨 확인", now);
            }
            return view(purchaseOrderService.statusOf(storeId, purchaseOrderId), e);
        });
    }

    /** 발주 목록용 보내기 실행 상태. 보내기 전 API 거래처 발주(API · READY_TO_SEND)가 아니면 null. 매장 권한은 부르는 쪽이 확인했다 */
    public ExecutionStatus sendStatusOf(Long storeId, PurchaseOrderSummaryResponse order) {
        if (order.orderMethod() != PurchaseOrderChannel.API || order.status() != PurchaseOrderStatus.READY_TO_SEND) {
            return null;
        }
        return approvalService.purchaseOrderSendOf(storeId, order.id()).map(ApprovalExecution::status).orElse(null);
    }

    private ApprovalExecution execution(Long storeId, Long purchaseOrderId) {
        return approvalService.purchaseOrderSendOf(storeId, purchaseOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문 보내기 요청이 없는 발주예요 (승인 발주만 보낸다)"));
    }

    private static PurchaseOrderSendResponse view(PurchaseOrderStatus orderStatus, ApprovalExecution e) {
        boolean retryable = e.status() == ExecutionStatus.FAILED && e.retryable() && orderStatus == PurchaseOrderStatus.READY_TO_SEND;
        boolean needsOwnerCheck = e.status() == ExecutionStatus.CHECKING && e.checkCount() >= MAX_CHECKS;
        return new PurchaseOrderSendResponse(e.purchaseOrderId(), orderStatus, e.status(), e.errorMsg(), e.externalRef(), e.executedAt(),
                e.lastCheckedAt(), e.checkCount(), retryable, needsOwnerCheck, e.scopeCheck(), e.resultSummary());
    }

    // ---- 보내기 직전 대조 ----

    /**
     * 승인 범위(실행 요청) vs 거래처의 지금 상품. 다른 점마다 issue { code, itemId, sku, message }.
     * PRODUCT_NOT_FOUND · OUT_OF_STOCK · SELLER_CHANGED · PRICE_INCREASED(단가가 오름, 내린 것은 괜찮다) · ARRIVAL_LATE(도착 예정이 승인한 날보다 늦거나 모름) ·
     * TOTAL_EXCEEDED(지금 값으로 계산한 총액이 승인한 최대 금액을 넘음)
     */
    static List<Map<String, Object>> scopeIssues(SendRequest request, PurchaseProductLookupService.SupplierProducts products, LocalDate today) {
        List<Map<String, Object>> issues = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (SendItem item : request.items()) {
            PurchaseLookupResponse.Product p = products.bySku().get(item.sku());
            if (p == null) {
                issues.add(issue("PRODUCT_NOT_FOUND", item, item.sku() + " 상품을 거래처에서 찾을 수 없어요"));
                total = total.add(item.unitPrice().multiply(BigDecimal.valueOf(item.qty()))).add(item.shippingFee());
                continue;
            }
            String name = p.name() == null ? item.sku() : p.name();
            if (!Boolean.TRUE.equals(p.inStock())) {
                issues.add(issue("OUT_OF_STOCK", item, name + " 이(가) 품절됐어요"));
            }
            if (item.sellerName() == null || p.sellerName() == null || !item.sellerName().strip().equals(p.sellerName().strip())) {
                issues.add(issue("SELLER_CHANGED", item, name + " 판매자가 바뀌었어요"));
            }
            BigDecimal price = p.price() == null ? null : BigDecimal.valueOf(p.price());
            if (price == null || price.compareTo(item.unitPrice()) > 0) {
                issues.add(issue("PRICE_INCREASED", item, name + " 가격이 " + won(item.unitPrice()) + " → " + (price == null ? "모름" : won(price)) + "으로 올랐어요"));
            }
            LocalDate arrival = p.expectedDeliveryDate();
            if (Boolean.TRUE.equals(p.inStock()) && (arrival == null || arrival.isAfter(item.deliverBy()))) {
                issues.add(issue("ARRIVAL_LATE", item, name + " 도착 예정일이 " + item.deliverBy() + " 보다 늦어요" + (arrival == null ? "" : " (" + arrival + ")")));
            }
            BigDecimal shipping = p.shippingFee() == null ? item.shippingFee() : BigDecimal.valueOf(p.shippingFee());
            total = total.add((price == null ? item.unitPrice() : price).multiply(BigDecimal.valueOf(item.qty()))).add(shipping);
        }
        if (total.compareTo(request.maxTotalAmount()) > 0) {
            Map<String, Object> over = new LinkedHashMap<>();
            over.put("code", "TOTAL_EXCEEDED");
            over.put("itemId", null);
            over.put("sku", null);
            over.put("message", "총액이 승인한 " + won(request.maxTotalAmount()) + " 보다 많은 " + won(total) + "이에요");
            issues.add(over);
        }
        return issues;
    }

    private static Map<String, Object> issue(String code, SendItem item, String message) {
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("code", code);
        issue.put("itemId", item.itemId());
        issue.put("sku", item.sku());
        issue.put("message", message);
        return issue;
    }

    private static Map<String, Object> scopeCheck(Instant now, List<Map<String, Object>> issues, String reason) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkedAt", now.toString());
        result.put("valid", reason == null && issues.isEmpty());
        result.put("issues", issues);
        if (reason != null) {
            result.put("reason", reason);
        }
        return result;
    }

    private static Map<String, Object> summary(PurchaseSupplierOrderClient.Result result) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("supplierOrderId", result.supplierOrderId());
        summary.put("acceptedSkus", result.accepted());
        summary.put("rejected", result.rejected().stream().map(r -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sku", r.sku());
            row.put("reason", r.reason());
            return row;
        }).toList());
        summary.put("expectedArrival", result.expectedArrival() == null ? null : result.expectedArrival().toString());
        return summary;
    }

    /** 주문 시각 = 처음 보낸 시각 (결과 확인으로 알게 됐어도) */
    private static Instant orderedAt(ApprovalExecution task, Instant now) {
        return task.executedAt() == null ? now : task.executedAt();
    }

    /** 실행 요청 → 보낼 줄 · 승인 범위. 읽을 수 없으면 null */
    static SendRequest requestOf(ApprovalExecution task) {
        try {
            Map<String, Object> body = task.requestBody();
            List<SendItem> items = new ArrayList<>();
            for (Object row : (List<?>) body.get("items")) {
                Map<?, ?> m = (Map<?, ?>) row;
                items.add(new SendItem(((Number) m.get("itemId")).longValue(), (String) m.get("sku"), ((Number) m.get("qty")).intValue(),
                        (String) m.get("sellerName"), decimal(m.get("unitPrice")), decimal(m.get("shippingFee")),
                        LocalDate.parse((String) m.get("deliverBy"))));
            }
            if (items.isEmpty() || items.stream().anyMatch(i -> i.sku() == null || i.qty() < 1)) {
                return null;
            }
            return new SendRequest(task.purchaseOrderId(), List.copyOf(items), decimal(body.get("maxTotalAmount")));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static BigDecimal decimal(Object value) {
        return new BigDecimal(value.toString());
    }

    private static String won(BigDecimal amount) {
        return NumberFormat.getIntegerInstance(Locale.KOREA).format(amount) + "원";
    }
}
