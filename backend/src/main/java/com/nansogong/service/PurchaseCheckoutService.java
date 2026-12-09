package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.IntegrationMallConnectionResponse;
import com.nansogong.dto.PurchaseCheckoutExecution;
import com.nansogong.dto.PurchaseCheckoutLine;
import com.nansogong.dto.PurchaseCheckoutView;
import com.nansogong.dto.PurchaseOrderResponse;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.exception.MallAuthRequiredException;
import com.nansogong.exception.PurchaseExecutorNotConfiguredException;
import com.nansogong.model.ExecutionStatus;
import com.nansogong.model.IntegrationMallStatus;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 쇼핑몰 주문서 만들기 (#408, #457 결정 6 · 9 · 10). 주문서 한 번 = execution(PURCHASE_CHECKOUT) 하나, 명령 기록은 runtime_context.commands.
 * [주문서 만들기] 트랜잭션에서 발주를 REQUESTED 로 바꾸고 실행 · 명령 · 토큰을 만든 뒤, 커밋 뒤에 실행기에 보낸다 (실행기가 202 전에 mall-session 을 부르므로).
 * 잠금 순서: 실행 → 발주. 실행기 · Python 호출 동안 DB 를 잠그지 않는다.
 */
@Slf4j
@Service
public class PurchaseCheckoutService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 마지막 결제 확인이 실패하면 이만큼 뒤에 다시 확인한다 (실행기는 조회 오류 · 로그인 필요를 바로 답한다 → 사장님이 다시 연결할 시간을 둔다) */
    static final java.time.Duration FINAL_CHECK_RETRY_AFTER = java.time.Duration.ofMinutes(10);

    private final StoreService storeService;
    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final PurchaseSupplierRepository purchaseSupplierRepository;
    private final ApprovalService approvalService;                       // 실행 기록은 에이전트 · 승인 쪽 service 로만
    private final IntegrationMallConnectService mallConnectService;      // 쇼핑몰 연결 상태는 연동 쪽 service 로만
    private final InventoryItemService inventoryItemService;
    private final PurchaseCommandTokenService commandTokens;
    private final PurchaseExecutorClient executorClient;
    private final AgentJobStartService agentJobStartService;            // AI 작업은 에이전트 쪽 service 로만
    private final PurchaseCheckoutResultService resultService;
    private final TransactionTemplate tx;

    public PurchaseCheckoutService(StoreService storeService, PurchaseOrderService purchaseOrderService, PurchaseOrderRepository purchaseOrderRepository,
                                   PurchaseSupplierRepository purchaseSupplierRepository, ApprovalService approvalService,
                                   IntegrationMallConnectService mallConnectService, InventoryItemService inventoryItemService,
                                   PurchaseCommandTokenService commandTokens, PurchaseExecutorClient executorClient,
                                   AgentJobStartService agentJobStartService, PurchaseCheckoutResultService resultService,
                                   PlatformTransactionManager transactionManager) {
        this.storeService = storeService;
        this.purchaseOrderService = purchaseOrderService;
        this.purchaseOrderRepository = purchaseOrderRepository;
        this.purchaseSupplierRepository = purchaseSupplierRepository;
        this.approvalService = approvalService;
        this.mallConnectService = mallConnectService;
        this.inventoryItemService = inventoryItemService;
        this.commandTokens = commandTokens;
        this.executorClient = executorClient;
        this.agentJobStartService = agentJobStartService;
        this.resultService = resultService;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** @param created 새로 만들었으면 true (201), 진행 중인 주문서를 돌려줬으면 false (200) */
    public record Created(PurchaseOrderResponse order, boolean created) {}

    /** 명령 하나를 보낼 재료 (토큰 원문은 메모리에만) */
    record Dispatch(Long executionId, UUID commandId, String token) {}

    /**
     * [주문서 만들기] (설계 6-1). 진행 중인 주문서가 있으면 그것을 돌려준다 (두 번 눌러도 하나).
     * @throws ResponseStatusException 403 다른 매장, 404 없는 발주, 409 주문 대기가 아님 · 승인 범위 · 도착 기한 · 옵션 문제
     * @throws MallAuthRequiredException 409 MALL_AUTH_REQUIRED: 그 쇼핑몰을 연결하지 않았거나 연결이 만료됨
     * @throws PurchaseExecutorNotConfiguredException 503 EXECUTOR_NOT_CONFIGURED: 실행기 주소가 없다 (아무것도 바꾸지 않는다.
     *         받아 두면 발주가 REQUESTED 로 빠져 명령 만료 + 10분 뒤에야 주문 대기로 돌아온다)
     */
    public Created create(Long memberId, Long storeId, Long purchaseOrderId) {
        storeService.checkOwner(memberId, storeId);
        if (!executorClient.configured()) {
            throw new PurchaseExecutorNotConfiguredException();
        }
        Object result = tx.execute(s -> {
            PurchaseOrder order = purchaseOrderRepository.findByIdAndStoreIdForUpdate(purchaseOrderId, storeId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "발주를 찾을 수 없습니다: " + purchaseOrderId));
            Optional<PurchaseCheckoutExecution> latest = approvalService.latestPurchaseCheckout(storeId, purchaseOrderId);
            if (latest.isPresent() && inProgress(latest.get())) {
                return Boolean.FALSE;
            }
            PurchaseSupplier supplier = purchaseSupplierRepository.findByIdAndStoreId(order.getSupplierId(), storeId).orElse(null);
            String mallKey = supplier == null ? null : supplier.getMallKey();
            if (mallKey == null || !connected(storeId, mallKey)) {
                throw MallAuthRequiredException.authRequired();
            }
            List<PurchaseCheckoutLine> lines = purchaseOrderService.beginCheckout(storeId, purchaseOrderId, LocalDate.now(KST));
            long maxTotal = order.getTotalAmount().setScale(0, RoundingMode.HALF_UP).longValueExact();
            int round = approvalService.purchaseCheckoutCount(storeId, purchaseOrderId) + 1;
            Long executionId = approvalService.createPurchaseCheckout(storeId, lines.get(0).approvalId(), purchaseOrderId,
                    "PURCHASE_CHECKOUT:" + purchaseOrderId + ":" + round, requestBody(memberId, mallKey, maxTotal, lines));
            UUID commandId = UUID.randomUUID();
            Instant now = Instant.now();
            Map<String, Object> command = PurchaseCheckoutCommands.createCheckout(commandId, storeId, executionId, lines, maxTotal, now);
            String token = commandTokens.issue(commandId, storeId, mallKey, "CREATE_CHECKOUT", executionId,
                    PurchaseCheckoutCommands.instant(command.get("expiresAt")));
            approvalService.updatePurchaseCheckout(executionId, current -> new ApprovalService.CheckoutChange(
                    PurchaseCheckoutCommands.withCommand(current.runtimeContext(), PurchaseCheckoutCommands.commandEntry(command)), null, null, null, null));
            log.info("주문서 만들기 storeId={} purchaseOrderId={} executionId={} commandId={}", storeId, purchaseOrderId, executionId, commandId);
            return new Dispatch(executionId, commandId, token);
        });
        if (result instanceof Dispatch dispatch) {
            dispatch(dispatch.executionId(), dispatch.commandId(), dispatch.token());
            return new Created(order(storeId, purchaseOrderId), true);
        }
        return new Created(order(storeId, purchaseOrderId), false);
    }

    /**
     * 명령 하나를 실행기에 보내고 결과를 기록한다 (트랜잭션 밖에서 부른다). 202 · CREATE_CHECKOUT 이면 AI 작업을 시작하고,
     * 400 · 401 이면 그 명령을 실패로 처리한다. 그 밖은 다시 보낼 차례로 남긴다 (30초 작업).
     */
    void dispatch(Long executionId, UUID commandId, String token) {
        PurchaseCheckoutExecution execution = approvalService.purchaseCheckout(executionId).orElse(null);
        Map<String, Object> entry = execution == null ? null : PurchaseCheckoutCommands.findCommand(execution.runtimeContext(), commandId);
        if (entry == null || entry.get("result") != null) {
            return;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> command = (Map<String, Object>) entry.get("command");
        PurchaseExecutorClient.Outcome outcome = executorClient.send(command, token);
        String dispatch = switch (outcome) {
            case ACCEPTED -> PurchaseCheckoutCommands.DISPATCH_ACCEPTED;
            case REJECTED -> PurchaseCheckoutCommands.DISPATCH_REJECTED;
            case RETRY -> PurchaseCheckoutCommands.DISPATCH_PENDING;
        };
        Instant now = Instant.now();
        approvalService.updatePurchaseCheckout(executionId, current -> {
            Map<String, Object> e = PurchaseCheckoutCommands.findCommand(current.runtimeContext(), commandId);
            if (e == null || e.get("result") != null) {
                return null;
            }
            Map<String, Object> changes = new LinkedHashMap<>();
            // 이미 받은 명령(ACCEPTED)을 재전송이 실패했다고 PENDING 으로 되돌리지 않는다
            if (!(PurchaseCheckoutCommands.DISPATCH_ACCEPTED.equals(e.get("dispatch")) && outcome == PurchaseExecutorClient.Outcome.RETRY)) {
                changes.put("dispatch", dispatch);
            }
            changes.put("sendAttempts", ((Number) e.getOrDefault("sendAttempts", 0)).intValue() + 1);
            changes.put("lastSentAt", PurchaseCheckoutCommands.time(now));
            return new ApprovalService.CheckoutChange(PurchaseCheckoutCommands.updateCommand(current.runtimeContext(), commandId, changes),
                    null, null, null, null);
        });
        if (outcome == PurchaseExecutorClient.Outcome.ACCEPTED && "CREATE_CHECKOUT".equals(entry.get("type"))) {
            startAiJob(executionId, commandId);
        } else if (outcome == PurchaseExecutorClient.Outcome.REJECTED) {
            rejected(execution, commandId);
        }
    }

    // ---- 30초 작업 (설계 7, PurchaseCheckoutJob) ----

    static final int JOB_BATCH = 20;
    private static final java.time.Duration RESEND_BEFORE_EXPIRY = java.time.Duration.ofMinutes(1);

    /**
     * 주문서 실행마다 (만드는 중 · 결제 기다림, 최대 20건):
     * 1. 못 보낸 명령(PENDING)을 expiresAt 전까지 다시 보낸다
     * 2. 받았는데(ACCEPTED) 결과 없이 expiresAt 1분 전이 되면 같은 명령을 한 번 더 보낸다
     * 3. 받은 주문서 명령인데 AI 작업이 없으면 시작한다
     * 4. 결과 없이 expiresAt + 10분(토큰 끝)이 지나면 그 명령을 FAILED · EXPIRED 로 기록한다 (실행기 결과와 같은 처리)
     * 5. 주문서가 만료되면 마지막 결제 확인(LIST_ORDERS)을 보낸다 (결제가 없으면 결과 반영이 주문 대기로 되돌린다)
     * 실행마다 따로 처리한다. 하나가 실패해도 다음으로 넘어간다. @return 손댄 실행 수
     */
    public int runDue(Instant now) {
        int handled = 0;
        for (Long executionId : approvalService.purchaseCheckoutsNeedingWork(now, JOB_BATCH)) {
            try {
                if (runOne(executionId, now)) {
                    handled++;
                }
            } catch (RuntimeException e) {
                log.warn("주문서 작업 실패 executionId={} ({})", executionId, e.getMessage());
            }
        }
        return handled;
    }

    private boolean runOne(Long executionId, Instant now) {
        PurchaseCheckoutExecution execution = approvalService.purchaseCheckout(executionId).orElse(null);
        if (execution == null) {
            return false;
        }
        boolean touched = false;
        String mallKey = execution.requestBody() == null ? null : (String) execution.requestBody().get("mallKey");
        for (Map<String, Object> entry : PurchaseCheckoutCommands.commands(execution.runtimeContext())) {
            if (entry.get("result") != null) {
                continue;
            }
            UUID commandId = UUID.fromString((String) entry.get("commandId"));
            String type = (String) entry.get("type");
            Instant expiresAt = PurchaseCheckoutCommands.instant(entry.get("expiresAt"));
            String dispatch = (String) entry.get("dispatch");
            if (!now.isBefore(expiresAt.plus(PurchaseCommandTokenService.GRACE))) {
                resultService.expireCommand(new com.nansogong.dto.PurchaseCommandTokenClaims(commandId, execution.storeId(), mallKey, type,
                        executionId, expiresAt), now);
                touched = true;
                continue;
            }
            if (PurchaseCheckoutCommands.DISPATCH_PENDING.equals(dispatch) && now.isBefore(expiresAt)) {
                resend(execution, commandId, type, mallKey, expiresAt);
                touched = true;
            } else if (PurchaseCheckoutCommands.DISPATCH_ACCEPTED.equals(dispatch) && now.isBefore(expiresAt)
                    && !now.isBefore(expiresAt.minus(RESEND_BEFORE_EXPIRY)) && !Boolean.TRUE.equals(entry.get("resentBeforeExpiry"))) {
                approvalService.updatePurchaseCheckout(executionId, current -> new ApprovalService.CheckoutChange(
                        PurchaseCheckoutCommands.updateCommand(current.runtimeContext(), commandId, Map.of("resentBeforeExpiry", true)), null, null, null, null));
                resend(execution, commandId, type, mallKey, expiresAt);
                touched = true;
            } else if ("CREATE_CHECKOUT".equals(type) && PurchaseCheckoutCommands.DISPATCH_ACCEPTED.equals(dispatch) && entry.get("jobId") == null) {
                startAiJob(executionId, commandId);
                touched = true;
            }
        }
        Map<String, Object> payment = PurchaseCheckoutCommands.payment(execution.runtimeContext());
        Instant checkoutExpiresAt = execution.resultSummary() == null ? null : PurchaseCheckoutCommands.instantOrNull(execution.resultSummary().get("checkoutExpiresAt"));
        // 주문서가 만료되면 마지막 결제 확인. 확인이 실패해 결제 기다림이 남아 있으면 마지막 확인 FINAL_CHECK_RETRY_AFTER 뒤에 다시 보낸다
        // (requestPaymentCheck 가 진행 중인 확인은 건너뛴다)
        if (execution.status() == ExecutionStatus.SUCCEEDED && payment != null && "AWAITING".equals(payment.get("state"))
                && checkoutExpiresAt != null && !now.isBefore(checkoutExpiresAt) && finalCheckDue(payment, now)) {
            requestPaymentCheck(executionId, true).ifPresent(d -> dispatch(d.executionId(), d.commandId(), d.token()));
            touched = true;
        }
        return touched;
    }

    /** 마지막 확인을 보낼 때인가: 아직 실패한 적 없으면 바로, 실패했으면 마지막 확인 시각에서 FINAL_CHECK_RETRY_AFTER 뒤 */
    private static boolean finalCheckDue(Map<String, Object> payment, Instant now) {
        if (PurchaseCheckoutCommands.finalCheckFailures(payment) == 0) {
            return true;
        }
        Instant lastCheckedAt = PurchaseCheckoutCommands.instantOrNull(payment.get("lastCheckedAt"));
        return lastCheckedAt == null || !now.isBefore(lastCheckedAt.plus(FINAL_CHECK_RETRY_AFTER));
    }

    /** 같은 명령을 다시 보낸다 (토큰은 같은 범위로 새로 발급: 원문은 어디에도 두지 않으므로) */
    private void resend(PurchaseCheckoutExecution execution, UUID commandId, String type, String mallKey, Instant expiresAt) {
        String token = commandTokens.issue(commandId, execution.storeId(), mallKey, type, execution.executionId(), expiresAt);
        dispatch(execution.executionId(), commandId, token);
    }

    // ---- 결제 확인 (설계 6-2 · 7-5) ----

    /**
     * 돌아오기 화면 · [결제 확인]: 그 주문서의 결제를 쇼핑몰 주문 내역(LIST_ORDERS)으로 확인한다. 이미 결제 확인 · 확인 중이면 새로 보내지 않는다.
     * 쇼핑몰이 돌려보낸 값은 주문서를 찾는 데만 쓰고 결제 완료로 믿지 않는다. @return 발주 상세 (202)
     * @throws ResponseStatusException 403 다른 매장, 404 이 매장의 주문서가 아님
     */
    public PurchaseOrderResponse checkPayment(Long memberId, Long storeId, String checkoutId) {
        storeService.checkOwner(memberId, storeId);
        PurchaseCheckoutExecution execution = approvalService.purchaseCheckoutByCheckoutId(storeId, checkoutId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문서를 찾을 수 없어요: " + checkoutId));
        requestPaymentCheck(execution.executionId(), false).ifPresent(d -> dispatch(d.executionId(), d.commandId(), d.token()));
        return order(storeId, execution.purchaseOrderId());
    }

    /**
     * 결제 확인 명령(LIST_ORDERS)을 기록하고 토큰을 발급한다 (보내기는 부르는 쪽이 커밋 뒤에). 결제 기다림이 아니거나,
     * 결과를 기다리는 LIST_ORDERS 가 이미 있으면 빈 값. finalCheck = 주문서 만료 직후 마지막 확인 (결제가 없으면 주문 대기로 되돌린다)
     */
    Optional<Dispatch> requestPaymentCheck(Long executionId, boolean finalCheck) {
        Dispatch[] made = {null};
        tx.executeWithoutResult(s -> approvalService.updatePurchaseCheckout(executionId, current -> {
            Map<String, Object> payment = PurchaseCheckoutCommands.payment(current.runtimeContext());
            if (current.status() != ExecutionStatus.SUCCEEDED || payment == null || !"AWAITING".equals(payment.get("state"))) {
                return null;
            }
            boolean waiting = PurchaseCheckoutCommands.commands(current.runtimeContext()).stream()
                    .anyMatch(c -> "LIST_ORDERS".equals(c.get("type")) && c.get("result") == null
                            && !PurchaseCheckoutCommands.DISPATCH_REJECTED.equals(c.get("dispatch")));
            if (waiting) {
                return null;
            }
            String mallKey = current.requestBody() == null ? null : (String) current.requestBody().get("mallKey");
            UUID commandId = UUID.randomUUID();
            Map<String, Object> command = PurchaseCheckoutCommands.listOrders(commandId, current.storeId(), current.createdAt(), Instant.now());
            String token = commandTokens.issue(commandId, current.storeId(), mallKey, "LIST_ORDERS", executionId,
                    PurchaseCheckoutCommands.instant(command.get("expiresAt")));
            Map<String, Object> context = PurchaseCheckoutCommands.withCommand(current.runtimeContext(), PurchaseCheckoutCommands.commandEntry(command));
            if (finalCheck) {
                context = PurchaseCheckoutCommands.withPayment(context, Map.of("finalCheck", true));
            }
            made[0] = new Dispatch(executionId, commandId, token);
            return new ApprovalService.CheckoutChange(context, null, null, null, null);
        }));
        return Optional.ofNullable(made[0]);
    }

    /** 결제만 남은 주문서 목록 (24-4 화면). 결제 확인 전 · 만료 전만 */
    public List<PurchaseOrderResponse> awaitingPayments(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        Instant now = Instant.now();
        List<PurchaseOrderResponse> result = new ArrayList<>();
        for (PurchaseCheckoutExecution execution : approvalService.awaitingPurchaseCheckouts(storeId)) {
            PurchaseOrderResponse detail = order(storeId, execution.purchaseOrderId());
            PurchaseCheckoutView view = detail.checkout();
            if (view != null && (view.state().equals("AWAITING_PAYMENT") || view.state().equals("CHECKING_PAYMENT"))
                    && (view.checkoutExpiresAt() == null || view.checkoutExpiresAt().isAfter(now))) {
                result.add(detail);
            }
        }
        return result;
    }

    /**
     * 실행기가 받은 주문서 명령의 AI 작업을 시작하고 명령 기록에 작업 번호를 남긴다 (contracts/browser-tools: 202 뒤 Spring 이 시작).
     * 매장에 진행 중인 작업이 있거나(409) Python 에 넘기지 못하면(503) 로그만 남기고 30초 작업이 다시 한다
     */
    void startAiJob(Long executionId, UUID commandId) {
        PurchaseCheckoutExecution execution = approvalService.purchaseCheckout(executionId).orElse(null);
        if (execution == null || execution.requestBody() == null) {
            return;
        }
        Map<String, Object> entry = PurchaseCheckoutCommands.findCommand(execution.runtimeContext(), commandId);
        if (entry == null || entry.get("jobId") != null || entry.get("result") != null) {
            return;
        }
        Long memberId = execution.requestBody().get("memberId") instanceof Number n ? n.longValue() : null;
        Long jobId;
        try {
            jobId = agentJobStartService.startPurchaseExecute(execution.storeId(), memberId, executionId, commandId).jobId();
        } catch (ResponseStatusException e) {
            log.warn("주문서 AI 작업을 시작하지 못함 executionId={} commandId={} status={}", executionId, commandId, e.getStatusCode().value());
            return;
        }
        approvalService.updatePurchaseCheckout(executionId, current -> new ApprovalService.CheckoutChange(
                PurchaseCheckoutCommands.updateCommand(current.runtimeContext(), commandId, Map.of("jobId", jobId)), null, null, null, null));
    }

    /** 실행기가 400 · 401 로 거절한 명령: 주문서 명령이면 실행 실패 + 주문 대기로 되돌림. 결제 확인 명령이면 다음 확인 때 다시 */
    private void rejected(PurchaseCheckoutExecution execution, UUID commandId) {
        Map<String, Object> entry = PurchaseCheckoutCommands.findCommand(execution.runtimeContext(), commandId);
        if (entry == null || !"CREATE_CHECKOUT".equals(entry.get("type"))) {
            return;
        }
        tx.executeWithoutResult(s -> {
            PurchaseCheckoutExecution failed = approvalService.updatePurchaseCheckout(execution.executionId(), current ->
                    current.status() == ExecutionStatus.RUNNING
                            ? new ApprovalService.CheckoutChange(null, ExecutionStatus.FAILED, null, null, PurchaseCheckoutCommands.failureMessage(null))
                            : null);
            if (failed.status() == ExecutionStatus.FAILED) {
                purchaseOrderService.reopenQueue(execution.storeId(), execution.purchaseOrderId(), "실행기가 주문서 명령을 거절함", Instant.now());
            }
        });
        log.warn("실행기가 주문서 명령을 거절함 executionId={} commandId={}", execution.executionId(), commandId);
    }

    /** 발주 상세 + 쇼핑몰 주문서 칸 (매장 권한은 부르는 쪽이 확인했다) */
    PurchaseOrderResponse order(Long storeId, Long purchaseOrderId) {
        PurchaseOrderResponse detail = purchaseOrderService.getOrderUnchecked(storeId, purchaseOrderId);
        return detail.withCheckout(view(storeId, purchaseOrderId));
    }

    /** 그 발주의 마지막 주문서 칸 (없으면 null) */
    public PurchaseCheckoutView view(Long storeId, Long purchaseOrderId) {
        return approvalService.latestPurchaseCheckout(storeId, purchaseOrderId)
                .map(execution -> PurchaseCheckoutCommands.view(execution, itemNames(storeId, execution)))
                .orElse(null);
    }

    /** 발주 목록용 주문서 상태만 (품목 이름은 읽지 않는다). 주문서를 만든 쇼핑몰 발주(BROWSER · REQUESTED)가 아니면 null. 매장 권한은 부르는 쪽이 확인했다 */
    public String checkoutStateOf(Long storeId, PurchaseOrderSummaryResponse order) {
        if (order.orderMethod() != PurchaseOrderChannel.BROWSER || order.status() != PurchaseOrderStatus.REQUESTED) {
            return null;
        }
        return approvalService.latestPurchaseCheckout(storeId, order.id())
                .map(execution -> PurchaseCheckoutCommands.view(execution, id -> null).state())
                .orElse(null);
    }

    private java.util.function.Function<Long, String> itemNames(Long storeId, PurchaseCheckoutExecution execution) {
        List<Long> ids = new ArrayList<>();
        if (execution.requestBody() != null && execution.requestBody().get("items") instanceof List<?> items) {
            items.forEach(o -> {
                if (o instanceof Map<?, ?> item && item.get("itemId") instanceof Number id) {
                    ids.add(id.longValue());
                }
            });
        }
        Map<Long, InventoryItemResponse> found = ids.isEmpty() ? Map.of() : inventoryItemService.getItemsByIds(storeId, ids);
        return id -> found.get(id) == null ? null : found.get(id).name();
    }

    /** 진행 중인 주문서: 만드는 중 · 결제 기다림 */
    static boolean inProgress(PurchaseCheckoutExecution execution) {
        if (execution.status() == ExecutionStatus.RUNNING) {
            return true;
        }
        Map<String, Object> payment = PurchaseCheckoutCommands.payment(execution.runtimeContext());
        return execution.status() == ExecutionStatus.SUCCEEDED && payment != null && "AWAITING".equals(payment.get("state"));
    }

    private boolean connected(Long storeId, String mallKey) {
        return mallConnectService.connectionsOf(storeId).stream()
                .filter(c -> mallKey.equals(c.mallKey()))
                .map(IntegrationMallConnectionResponse::status)
                .anyMatch(status -> status == IntegrationMallStatus.CONNECTED);
    }

    /** 실행 request_body: 명령 payload 재료 + 누른 사장님(AI 작업 · 새 제안 시작용) + 쇼핑몰. 줄마다 품목 번호를 함께 둔다 (빠진 품목 표시 · 새 제안) */
    private static Map<String, Object> requestBody(Long memberId, String mallKey, long maxTotal, List<PurchaseCheckoutLine> lines) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (PurchaseCheckoutLine line : lines) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("lineId", line.lineId());
            item.put("itemId", line.itemId());
            item.put("approvalId", line.approvalId());
            item.put("productId", line.productRef());
            item.put("optionId", line.optionId());
            item.put("optionName", line.optionName());
            item.put("qty", line.qty());
            item.put("sellerName", line.sellerName());
            item.put("deliverBy", line.deliverBy().toString());
            items.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("memberId", memberId);
        body.put("mallKey", mallKey);
        body.put("maxTotalAmount", maxTotal);
        body.put("items", items);
        return body;
    }
}
