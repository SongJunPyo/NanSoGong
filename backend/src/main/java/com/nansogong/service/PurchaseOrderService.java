package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.PurchaseOrderCreateRequest;
import com.nansogong.dto.PurchaseManualResultRequest;
import com.nansogong.dto.PurchaseOrderResponse;
import com.nansogong.model.PurchasePaymentStatus;
import com.nansogong.dto.PurchaseCheckoutLine;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.dto.PurchaseQueueResponse;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderItem;
import com.nansogong.model.PurchaseOrderLineStatus;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.repository.PurchaseOrderItemRepository;
import com.nansogong.repository.PurchaseOrderItemRepository.ItemIncomingQty;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository.LineReceiptSum;
import com.nansogong.repository.PurchaseSupplierRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 직접 발주 등록 · 조회 · 줄 잔량 닫기 · 발주 취소 (UF-13 직접 주문 등록, UF-14 미입고 잔량, 구현-3-9 ~ 3-14 중 최소 범위).
 * 사장님이 밖에서 이미 주문한 내용을 남긴다: 발주 REQUESTED · 줄 ORDERED · 결제 UNKNOWN (앱이 결제를 확인하지 않음).
 * 화면용 메서드는 맨 앞에서 StoreService.checkOwner 로 내 매장인지 확인한다 (남의 매장이면 403). 도메인 사이 조회 계약은 부르는 쪽이 확인한다.
 * 품목은 재고 도메인 계약(InventoryItemService.validateSameStore · getItemsByIds)으로만 읽는다.
 *
 * TODO(예외): 공용 BusinessException · GlobalExceptionHandler 가 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseOrderService {

    /** 직접 발주 workflow_key 앞부분. 뒤에 매장 번호와 Idempotency-Key 를 붙인다 */
    private static final String MANUAL_KEY_PREFIX = "MANUAL:";
    /** purchase_order.workflow_key 칸 길이 */
    private static final int WORKFLOW_KEY_LENGTH = 64;
    /** DECIMAL(19,2) 의 정수 자리 수 */
    private static final int MONEY_INTEGER_DIGITS = 17;
    /** 발주 취소로 닫은 줄의 close_reason 앞말 */
    private static final String CANCEL_REASON = "발주 취소";
    /** 주문 대기에서 뺀 줄의 close_reason (#464) */
    static final String QUEUE_REMOVE_REASON = "주문 대기에서 뺌";
    /** 단골 가게 결과 입력에서 주문하지 않은 줄(qty 0)의 close_reason (#423). 지난 단가 조회가 이 줄을 뺀다 */
    static final String MANUAL_NOT_ORDERED_REASON = "주문 안 함";
    /** 관리 단위 수량 소수 자리 (DECIMAL(19,3)) */
    private static final int QTY_SCALE = 3;
    /** 도착 예정일(날짜)을 비교하는 기준 시간대 */
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final StoreService storeService;
    private final InventoryItemService inventoryItemService;
    private final PurchaseSupplierRepository purchaseSupplierRepository;
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final PurchaseOrderItemRepository purchaseOrderItemRepository;
    private final ApprovalService approvalService;               // 승인 발주의 보내기 실행은 에이전트 · 승인 쪽 service 로만 (#408)
    private final PurchaseReceiptItemRepository purchaseReceiptItemRepository;

    /**
     * 직접 발주 등록. idempotencyKey(Idempotency-Key 헤더)가 같은 재요청이면 새로 만들지 않고 처음 발주를 돌려준다.
     * 없으면 서버가 만든다 (중복을 막지 못한다).
     * 같은 매장의 직접 발주 등록은 잠금으로 한 번에 하나씩 처리한다 (같은 키 동시 요청 · 같은 이름 거래처 중복 생성 방지).
     */
    @Transactional
    public PurchaseOrderResponse createManual(Long memberId, Long storeId, PurchaseOrderCreateRequest request, String idempotencyKey) {
        storeService.checkOwner(memberId, storeId);
        String workflowKey = manualKey(storeId, idempotencyKey);
        purchaseOrderRepository.lockManualOrder(storeId);
        var existing = purchaseOrderRepository.findByWorkflowKey(workflowKey);
        if (existing.isPresent()) {
            log.info("직접 발주 재요청 무시 storeId={} purchaseOrderId={}", storeId, existing.get().getId());
            return detail(existing.get());
        }

        Instant orderedAt = request.orderedAt() == null ? Instant.now() : request.orderedAt().toInstant();
        if (orderedAt.isAfter(Instant.now())) {
            throw badRequest("주문 시각은 미래일 수 없습니다");
        }
        List<Long> itemIds = request.lines().stream().map(PurchaseOrderCreateRequest.Line::itemId).toList();
        inventoryItemService.validateSameStore(storeId, itemIds);   // 하나라도 다른 매장 품목이면 400
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, itemIds);
        PurchaseSupplier supplier = resolveSupplier(storeId, request);

        List<LineDraft> drafts = request.lines().stream().map(line -> LineDraft.of(line, items.get(line.itemId()))).toList();
        BigDecimal subtotal = drafts.stream().map(LineDraft::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal total = request.shippingFee() == null ? subtotal : subtotal.add(request.shippingFee());
        if (total.precision() - total.scale() > MONEY_INTEGER_DIGITS) {
            throw badRequest("발주 금액이 너무 큽니다: " + total);
        }

        PurchaseOrder order = PurchaseOrder.manual(storeId, supplier.getId(), subtotal, request.shippingFee(), orderedAt,
                request.expectedArrival(), blankToNull(request.externalOrderRef()), workflowKey);
        purchaseOrderRepository.saveAndFlush(order);   // 줄에 발주 번호를 넣고 응답에 생성 시각을 채우려고 바로 저장한다
        List<PurchaseOrderItem> lines = drafts.stream()
                .map(d -> PurchaseOrderItem.ordered(storeId, order.getId(), d.itemId(), d.quantity(), d.unitsPerOrder(),
                        d.unitPrice(), d.productName(), d.productRef(), d.purchaseUnit()))
                .toList();
        purchaseOrderItemRepository.saveAllAndFlush(lines);
        log.info("직접 발주 등록 storeId={} purchaseOrderId={} lines={}", storeId, order.getId(), lines.size());
        return detail(order, supplier.getName(), lines, items);
    }

    /** 승인 발주의 줄 = 승인한 발주 제안 payload 한 줄 (#400) */
    public record ApprovedLine(Long itemId, int qty, BigDecimal unitsPerOrder, BigDecimal unitPrice, BigDecimal shippingFee,
                               String productName, String productRef, String optionId, String optionName, LocalDate expectedArrival) {}

    /**
     * 승인 발주를 만든다 (#400, 발주 제안 승인이 부른다). READY_TO_SEND · 결제 PENDING, 보내기는 P5.
     * 금액: 소계 = Σ qty × unitPrice, 배송비 = 줄 배송비 합 (발주 제안과 같은 가정), 도착 예정일 = 줄 중 가장 늦은 날.
     * workflowKey(= 제안 업무 키)가 UNIQUE 라 승인 하나에 발주 하나다. 부르는 쪽 트랜잭션(결정 기록)에 묶인다. 매장 권한은 부르는 쪽이 확인한다.
     *
     * @throws ResponseStatusException 409: 없거나 다른 매장 · 사용 중지된 품목이 있을 때 (승인하지 않는다)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PurchaseOrderResponse createApproved(Long storeId, Long supplierId, PurchaseOrderChannel orderMethod, Long approvalId,
                                                String workflowKey, List<ApprovedLine> lines) {
        Map<Long, InventoryItemResponse> items = usableItems(storeId, lines.stream().map(ApprovedLine::itemId).toList());
        BigDecimal subtotal = lines.stream().map(l -> l.unitPrice().multiply(BigDecimal.valueOf(l.qty()))).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal shipping = lines.stream().map(ApprovedLine::shippingFee).reduce(BigDecimal.ZERO, BigDecimal::add);
        LocalDate arrival = lines.stream().map(ApprovedLine::expectedArrival).max(LocalDate::compareTo).orElse(null);

        PurchaseOrder order = PurchaseOrder.approved(storeId, supplierId, orderMethod, approvalId, subtotal, shipping, arrival, workflowKey);
        purchaseOrderRepository.saveAndFlush(order);
        List<PurchaseOrderItem> saved = lines.stream()
                .map(l -> PurchaseOrderItem.approved(storeId, order.getId(), l.itemId(), BigDecimal.valueOf(l.qty()), l.unitsPerOrder(),
                        l.unitPrice(), l.productName(), l.productRef(), l.optionId(), purchaseUnitOf(items.get(l.itemId()))))
                .toList();
        purchaseOrderItemRepository.saveAllAndFlush(saved);
        log.info("승인 발주 생성 storeId={} purchaseOrderId={} approvalId={} lines={}", storeId, order.getId(), approvalId, saved.size());
        String supplierName = purchaseSupplierRepository.findById(supplierId).map(PurchaseSupplier::getName).orElse(null);
        return detail(order, supplierName, saved, items);
    }

    /** 이 매장에서 그 업무 키로 만든 발주 (승인 발주를 같은 결정 재요청에 돌려줄 때, #400). 없으면 빈 값 */
    @Transactional(readOnly = true)
    public Optional<PurchaseOrderResponse> findByWorkflowKey(Long storeId, String workflowKey) {
        return purchaseOrderRepository.findByWorkflowKey(workflowKey)
                .filter(order -> order.getStoreId().equals(storeId))
                .map(this::detail);
    }

    // ---- 쇼핑몰 주문 대기 (#464 · #457 결정 6) ----

    /**
     * 쇼핑몰(BROWSER) 후보 · 단골 가게(MANUAL, #423) 줄 승인을 그 거래처의 주문 대기에 줄 하나로 더한다 (발주 제안 승인이 부른다). 열린 주문 대기가 없으면 만든다.
     * 단골 가게 줄은 단가를 모를 수 있다 (그때 주문 대기 금액도 null, 결과 입력에서 채운다).
     * 줄에 승인(approvalId) · 후보 단독 배송비를 두고, 주문 대기 금액(상품 금액 · 배송비 · 총액 = 금액 상한) · 도착 예정일을 남은 줄로 다시 정한다.
     * 보내기 실행 요청은 만들지 않는다 ([주문서 만들기], #408). 줄은 끝나지 않은 발주의 줄이라 바로 입고 예정에 들어간다.
     * 같은 승인으로 다시 부르면 줄을 더하지 않고 그 줄의 발주를 돌려준다. 부르는 쪽 트랜잭션(결정 기록)에 묶인다. 매장 권한은 부르는 쪽이 확인한다.
     * 잠금: 매장 · 거래처 주문 대기 잠금 → 열린 주문 대기 행을 잠그며 읽기 (두 품목을 동시에 승인해도 주문 대기가 하나, 동시에 취소된 주문 대기에는 붙이지 않는다)
     *
     * @throws ResponseStatusException 409: 없거나 다른 매장 · 사용 중지된 품목이면 (승인하지 않는다)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PurchaseOrderResponse addToQueue(Long storeId, Long supplierId, PurchaseOrderChannel orderMethod, Long approvalId, ApprovedLine line) {
        Optional<PurchaseOrderItem> existing = purchaseOrderItemRepository.findByStoreIdAndApprovalId(storeId, approvalId);
        if (existing.isPresent()) {
            return detail(lockOrder(storeId, existing.get().getPurchaseOrderId()));
        }
        Map<Long, InventoryItemResponse> items = usableItems(storeId, List.of(line.itemId()));
        purchaseOrderRepository.lockQueue(storeId, supplierId);
        // 잠그며 읽는다 (그사이 취소된 주문 대기면 빈 값 → 새로 만든다. 먼저 읽고 잠그면 취소가 되돌아간다, #464 리뷰)
        PurchaseOrder queue = purchaseOrderRepository.findOpenQueue(storeId, supplierId)
                .orElseGet(() -> purchaseOrderRepository.saveAndFlush(PurchaseOrder.queue(storeId, supplierId, orderMethod, queueKey(storeId, supplierId))));
        purchaseOrderItemRepository.saveAndFlush(PurchaseOrderItem.queued(storeId, queue.getId(), line.itemId(), BigDecimal.valueOf(line.qty()),
                line.unitsPerOrder(), line.unitPrice(), line.productName(), line.productRef(), line.optionId(), line.optionName(),
                purchaseUnitOf(items.get(line.itemId())), approvalId, line.shippingFee()));
        List<PurchaseOrderItem> lines = recalculateQueue(queue, line.expectedArrival());
        log.info("주문 대기에 추가 storeId={} purchaseOrderId={} approvalId={} lines={}", storeId, queue.getId(), approvalId, lines.size());
        return detail(queue);
    }

    /** 그 승인으로 만든 주문 대기 줄의 발주 (같은 결정 재요청에 돌려줄 때, #464). 없으면 빈 값 */
    @Transactional(readOnly = true)
    public Optional<PurchaseOrderResponse> findByApprovalId(Long storeId, Long approvalId) {
        return purchaseOrderItemRepository.findByStoreIdAndApprovalId(storeId, approvalId)
                .flatMap(line -> purchaseOrderRepository.findByIdAndStoreId(line.getPurchaseOrderId(), storeId))
                .map(this::detail);
    }

    /** 매장의 쇼핑몰 주문 대기 목록 (먼저 만든 순). 줄은 빼지 않은 것만. 없으면 빈 목록 */
    @Transactional(readOnly = true)
    public List<PurchaseQueueResponse> getQueues(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        List<PurchaseOrder> queues = purchaseOrderRepository.findOpenQueues(storeId);
        if (queues.isEmpty()) {
            return List.of();
        }
        Map<Long, List<PurchaseOrderItem>> linesByOrder = purchaseOrderItemRepository
                .findByPurchaseOrderIdInOrderByPurchaseOrderIdAscIdAsc(queues.stream().map(PurchaseOrder::getId).toList()).stream()
                .filter(line -> !line.getLineStatus().isFinished())
                .collect(Collectors.groupingBy(PurchaseOrderItem::getPurchaseOrderId));
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId,
                linesByOrder.values().stream().flatMap(List::stream).map(PurchaseOrderItem::getItemId).distinct().toList());
        Map<Long, PurchaseSupplier> suppliers = purchaseSupplierRepository.findByStoreIdAndIdIn(storeId,
                queues.stream().map(PurchaseOrder::getSupplierId).distinct().toList()).stream()
                .collect(Collectors.toMap(PurchaseSupplier::getId, Function.identity()));
        return queues.stream().map(queue -> {
            PurchaseSupplier supplier = suppliers.get(queue.getSupplierId());
            List<PurchaseQueueResponse.Line> lines = linesByOrder.getOrDefault(queue.getId(), List.of()).stream()
                    .map(line -> queueLine(line, items.get(line.getItemId())))
                    .toList();
            return new PurchaseQueueResponse(queue.getId(), queue.getSupplierId(), supplier == null ? null : supplier.getName(),
                    supplier == null ? null : supplier.getMallKey(), lines, queue.getSubtotal(), queue.getShippingFee(),
                    queue.getTotalAmount(), queue.getExpectedArrival(), queue.getCreatedAt(), queue.getOrderMethod(),
                    queue.getOrderMethod() == PurchaseOrderChannel.MANUAL && supplier != null ? supplier.getContact() : null,
                    pricedAmount(linesByOrder.getOrDefault(queue.getId(), List.of())));
        }).toList();
    }

    /**
     * 주문 대기에서 품목 빼기 (#464 · #457 결정 6): [주문서 만들기] 전(주문 대기 READY_TO_SEND)에만 된다.
     * 줄을 닫아(CLOSED_REMAINING, "주문 대기에서 뺌") 입고 예정에서 빼고, 금액 · 도착 예정일을 남은 줄로 다시 정한다. 마지막 줄을 빼면 발주를 취소한다.
     * 승인 기록은 그대로 둔다 (그 품목은 다시 "발주 신청"하면 새 업무 키로 추천받는다).
     * - 이미 뺀 줄이면 그대로 돌려준다
     * - 주문 대기가 아닌 발주(직접 발주 · 연동 거래처 발주 · 주문서를 만든 뒤) 409, 끝난 줄 409, 없거나 다른 매장 발주 · 다른 발주의 줄 404
     */
    @Transactional
    public PurchaseOrderResponse removeQueueLine(Long memberId, Long storeId, Long purchaseOrderId, Long lineId) {
        storeService.checkOwner(memberId, storeId);
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        PurchaseOrderItem line = purchaseOrderItemRepository.findById(lineId)
                .filter(found -> found.getPurchaseOrderId().equals(order.getId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "이 발주의 품목이 아닙니다: " + lineId));
        if (line.getLineStatus() == PurchaseOrderLineStatus.CLOSED_REMAINING && QUEUE_REMOVE_REASON.equals(line.getCloseReason())) {
            return detail(order);
        }
        if (!order.isQueue()) {
            throw conflict("주문 대기에 있는 발주만 품목을 뺄 수 있어요 (" + order.getStatus() + "): " + order.getId());
        }
        if (line.getLineStatus().isFinished()) {
            throw conflict("이미 끝난 품목이라 뺄 수 없어요 (" + line.getLineStatus() + "): " + lineId);
        }
        line.closeRemaining(QUEUE_REMOVE_REASON, Instant.now());
        purchaseOrderItemRepository.flush();
        List<PurchaseOrderItem> remaining = recalculateQueue(order, null);
        if (remaining.isEmpty()) {
            order.cancel();
            purchaseOrderRepository.flush();
        }
        log.info("주문 대기에서 품목 빼기 storeId={} purchaseOrderId={} lineId={} remaining={}", storeId, order.getId(), lineId, remaining.size());
        return detail(order);
    }

    // ---- 쇼핑몰 주문서 (#408). PurchaseCheckoutService · PurchaseCheckoutResultService 가 부른다. 매장 권한은 부르는 쪽이 확인한다 ----

    static final String CHECKOUT_EXCLUDED_REASON = "품절로 주문서에서 빠짐";

    /**
     * [주문서 만들기]: 주문 대기를 확인하고 REQUESTED 로 바꾼다 (열린 주문 대기에서 빠져 새 승인은 새 주문 대기로 간다).
     * 줄마다 승인 범위와 상품 · 옵션 · 수량 · 단가가 같아야 하고, 도착 기한이 지나지 않았고, 옵션 이름이 있어야 한다 (주문서 명령 칸).
     * 부르는 쪽 트랜잭션 안에서만. @return 명령 줄 (줄 번호 순)
     *
     * @throws ResponseStatusException 404 없는 발주, 409 주문 대기가 아님 · 줄 없음 · 승인 범위와 다름 · 도착 기한 지남 · 옵션 이름 없음
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<PurchaseCheckoutLine> beginCheckout(Long storeId, Long purchaseOrderId, LocalDate today) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (!order.isQueue() || order.getOrderMethod() != PurchaseOrderChannel.BROWSER) {
            throw conflict("쇼핑몰 주문 대기에 있는 발주만 주문서를 만들 수 있어요 (" + order.getStatus() + "): " + order.getId());
        }
        List<PurchaseOrderItem> open = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId()).stream()
                .filter(line -> !line.getLineStatus().isFinished())
                .toList();
        if (open.isEmpty()) {
            throw conflict("주문서에 담을 품목이 없어요: " + order.getId());
        }
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, open.stream().map(PurchaseOrderItem::getItemId).toList());
        List<PurchaseCheckoutLine> lines = new ArrayList<>();
        for (PurchaseOrderItem line : open) {
            String name = items.get(line.getItemId()) == null ? "품목 " + line.getItemId() : items.get(line.getItemId()).name();
            Map<String, Object> scopeItem = line.getApprovalId() == null ? null : approvalService.approvedScopeOf(storeId, line.getApprovalId())
                    .map(PurchaseOrderService::firstScopeItem).orElse(null);
            if (scopeItem == null || !sameAsScope(line, scopeItem)) {
                throw conflict(name + " 품목이 승인한 내용과 달라요. 그 품목을 빼고 다시 발주 신청해 주세요");
            }
            LocalDate deliverBy = LocalDate.parse(String.valueOf(scopeItem.get("deliverBy")));
            if (deliverBy.isBefore(today)) {
                throw conflict(name + " 도착 기한이 지나 다시 신청해 주세요");
            }
            Map<String, Object> options = line.getProductOptions();
            Object optionId = options == null ? null : options.get("optionId");
            Object optionName = options == null ? null : options.get("optionName");
            if (optionId == null || optionName == null || String.valueOf(optionName).isBlank()) {
                throw conflict(name + ": 옵션 정보가 없어요. 다시 발주 신청해 주세요");
            }
            lines.add(new PurchaseCheckoutLine(line.getId(), line.getApprovalId(), line.getItemId(), line.getProductRef(), optionId.toString(),
                    optionName.toString(), line.getQuantity().intValueExact(), String.valueOf(scopeItem.get("sellerName")), deliverBy));
        }
        order.markCheckoutRequested();
        purchaseOrderRepository.flush();
        log.info("주문서 시작 storeId={} purchaseOrderId={} lines={}", storeId, order.getId(), lines.size());
        return lines;
    }

    /**
     * 주문서를 만들지 못했거나 결제 없이 만료된 발주를 주문 대기로 되돌린다 (#408, domain.md 주문 대기 6).
     * 그 쇼핑몰에 열린 주문 대기가 없으면 READY_TO_SEND, 있으면 남은 줄을 그쪽으로 옮기고 되돌리는 발주는 취소한다 (열린 주문 대기는 하나).
     * REQUESTED 가 아니면(이미 되돌림 · 결제됨 · 취소) 아무것도 하지 않는다. 결제된 발주는 되돌리지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reopenQueue(Long storeId, Long purchaseOrderId, String reason, Instant now) {
        PurchaseOrder peek = purchaseOrderRepository.findByIdAndStoreId(purchaseOrderId, storeId).orElse(null);
        if (peek == null) {
            return;
        }
        purchaseOrderRepository.lockQueue(storeId, peek.getSupplierId());
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() != PurchaseOrderStatus.REQUESTED || order.getPaymentStatus() == PurchasePaymentStatus.PAID
                || order.getOrderMethod() != PurchaseOrderChannel.BROWSER || order.getApprovalId() != null) {
            return;
        }
        Optional<PurchaseOrder> openQueue = purchaseOrderRepository.findOpenQueue(storeId, order.getSupplierId());
        if (openQueue.isEmpty()) {
            order.markQueueReopened();
            purchaseOrderRepository.flush();
            log.info("주문 대기로 되돌림 storeId={} purchaseOrderId={} reason={}", storeId, order.getId(), reason);
            return;
        }
        PurchaseOrder target = openQueue.get();
        List<PurchaseOrderItem> moving = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId()).stream()
                .filter(line -> !line.getLineStatus().isFinished())
                .toList();
        moving.forEach(line -> line.moveTo(target.getId()));
        purchaseOrderItemRepository.flush();
        recalculateQueue(target, order.getExpectedArrival());
        recalculateQueue(order, null);
        order.cancel();
        purchaseOrderRepository.flush();
        log.info("주문 대기로 줄 옮김 storeId={} from={} to={} lines={} reason={}", storeId, order.getId(), target.getId(), moving.size(), reason);
    }

    /** 주문서가 승인 범위와 달라(SCOPE_MISMATCH) 보내지 않은 발주를 취소한다 (#408). REQUESTED · 미결제일 때만, 줄은 닫는다 (입고 예정에서 빠짐) */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelCheckout(Long storeId, Long purchaseOrderId, String reason, Instant now) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() != PurchaseOrderStatus.REQUESTED || order.getPaymentStatus() == PurchasePaymentStatus.PAID) {
            return;
        }
        purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId()).stream()
                .filter(line -> !line.getLineStatus().isFinished())
                .forEach(line -> line.closeRemaining(CANCEL_REASON + ": " + reason, now));
        order.cancel();
        purchaseOrderRepository.flush();
        log.info("주문서 범위 불일치로 발주 취소 storeId={} purchaseOrderId={}", storeId, order.getId());
    }

    /** 주문서에서 빠진 줄(EXCLUDED)을 닫고 금액을 다시 정한다 (#408). 이미 끝난 줄은 건너뛴다 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void closeExcludedLines(Long storeId, Long purchaseOrderId, Collection<Long> lineIds, String reason, Instant now) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId()).stream()
                .filter(line -> lineIds.contains(line.getId()) && !line.getLineStatus().isFinished())
                .forEach(line -> line.closeRemaining(reason == null ? CHECKOUT_EXCLUDED_REASON : reason, now));
        purchaseOrderItemRepository.flush();
        recalculateQueue(order, null);
    }

    /** 쇼핑몰 주문 내역으로 결제를 확인했다 (#408). REQUESTED · 미결제일 때만 기록한다 (두 번 불러도 처음 값) */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markCheckoutPaid(Long storeId, Long purchaseOrderId, BigDecimal paidAmount, Instant paidAt, String orderNo, Instant orderedAt) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() != PurchaseOrderStatus.REQUESTED || order.getPaymentStatus() == PurchasePaymentStatus.PAID) {
            return;
        }
        order.markPaid(paidAmount, paidAt, orderNo, orderedAt);
        purchaseOrderRepository.flush();
        log.info("주문서 결제 확인 storeId={} purchaseOrderId={}", storeId, order.getId());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstScopeItem(Map<String, Object> scope) {
        return scope.get("items") instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> item
                ? (Map<String, Object>) item : null;
    }

    /** 주문 대기 줄이 승인 범위 그대로인지 (상품 · 옵션 · 수량 · 단가). 줄은 승인 때 만들어 같아야 정상이다 */
    private static boolean sameAsScope(PurchaseOrderItem line, Map<String, Object> scopeItem) {
        Object optionId = line.getProductOptions() == null ? null : line.getProductOptions().get("optionId");
        return java.util.Objects.equals(line.getProductRef(), scopeItem.get("productRef"))
                && java.util.Objects.equals(optionId == null ? null : optionId.toString(), scopeItem.get("optionId") == null ? null : scopeItem.get("optionId").toString())
                && scopeItem.get("qty") instanceof Number qty && line.getQuantity().compareTo(BigDecimal.valueOf(qty.longValue())) == 0
                && scopeItem.get("unitPrice") != null && line.getUnitPrice().compareTo(new BigDecimal(scopeItem.get("unitPrice").toString())) == 0;
    }

    /**
     * 주문 대기의 금액 · 도착 예정일을 남은 줄(끝나지 않은 줄)로 다시 정한다. 상품 금액 = Σ 수량 × 단가, 배송비 = Σ 줄 배송비,
     * 도착 예정일 = max(지금 값(줄을 더할 때만) · 더한 줄의 도착 예정일). 줄을 뺄 때는 도착 예정일을 그대로 둔다 (줄마다 도착일을 두지 않아서). @return 남은 줄
     */
    private List<PurchaseOrderItem> recalculateQueue(PurchaseOrder queue, LocalDate addedArrival) {
        List<PurchaseOrderItem> remaining = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(queue.getId()).stream()
                .filter(line -> !line.getLineStatus().isFinished())
                .toList();
        QueueAmounts amounts = queueAmounts(remaining);
        LocalDate arrival = queue.getExpectedArrival();
        if (addedArrival != null && (arrival == null || addedArrival.isAfter(arrival))) {
            arrival = addedArrival;
        }
        queue.changeAmounts(amounts.subtotal(), amounts.shippingFee(), arrival);
        purchaseOrderRepository.flush();
        return remaining;
    }

    /**
     * 주문 대기 금액: 상품 금액 = Σ 줄 금액, 배송비 = Σ 줄 배송비(없으면 0). 끝난 줄(뺀 줄 등)은 넣지 않는다. 금액 상한 = 둘의 합.
     * 단가를 모르는 단골 가게 줄이 하나라도 있으면 상품 금액은 null (0원으로 채우지 않는다, #423)
     */
    record QueueAmounts(BigDecimal subtotal, BigDecimal shippingFee) {}

    static QueueAmounts queueAmounts(List<PurchaseOrderItem> lines) {
        List<PurchaseOrderItem> open = lines.stream().filter(line -> !line.getLineStatus().isFinished()).toList();
        BigDecimal subtotal = open.stream().anyMatch(line -> line.getUnitPrice() == null) ? null
                : open.stream().map(PurchaseOrderService::lineAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal shipping = open.stream().map(line -> line.getShippingFee() == null ? BigDecimal.ZERO : line.getShippingFee())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new QueueAmounts(subtotal, shipping);
    }

    /** 줄 금액 = 수량 × 단가 (원 아래 둘째 자리 반올림). 단가를 모르면 null */
    private static BigDecimal lineAmount(PurchaseOrderItem line) {
        return line.getUnitPrice() == null ? null : line.getUnitPrice().multiply(line.getQuantity()).setScale(2, RoundingMode.HALF_UP);
    }

    /** 단가를 아는 줄만 더한 상품 금액 (끝난 줄 제외). 단골 가게 주문 대기에 단가를 모르는 줄이 있을 때 화면이 함께 보여 준다 (#423) */
    static BigDecimal pricedAmount(List<PurchaseOrderItem> lines) {
        return lines.stream().filter(line -> !line.getLineStatus().isFinished()).map(PurchaseOrderService::lineAmount)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ---- 단골 가게 주문 결과 입력 (#423) ----

    /**
     * 단골 가게 주문 결과 입력: 사장님이 가게에 연락해 주문한 뒤 실제 수량 · 단가 · 배송비를 넣는다 → 발주 REQUESTED · 결제 UNKNOWN.
     * 금액은 서버가 다시 계산한다 (직접 발주와 같은 규칙: 줄 금액 = 수량 × 단가, 총액 = 상품 금액 + 배송비).
     * - 단골 가게 주문 대기(READY_TO_SEND · MANUAL)만 받는다 (아니면 409)
     * - 주문 대기에 남은 줄을 모두 보내야 한다. 빠진 줄 · 이 발주에 없는 줄 · 같은 줄 두 번은 400 (화면 오류로 빠진 줄과 일부러 안 산 줄을 구분할 수 없어서)
     * - qty 0 = 주문 안 함: 수량은 그대로 두고(quantity > 0 제약) CLOSED_REMAINING("주문 안 함")으로 닫아 입고 예정 · 금액에서 뺀다. 모두 0 이면 400 (발주 취소로)
     * - qty > 0 이면 단가가 필요하다 (400). 승인 수량과 달라도 받는다. 승인 범위는 고치지 않는다
     * - 주문 시각이 없으면 지금, 미래면 400
     * - 이미 결과를 입력한 발주에 같은 내용을 다시 보내면 바꾸지 않고 지금 상태를 준다 (응답 유실 후 재시도). 내용이 다르면 409
     */
    @Transactional
    public PurchaseOrderResponse recordManualResult(Long memberId, Long storeId, Long purchaseOrderId, PurchaseManualResultRequest request) {
        storeService.checkOwner(memberId, storeId);
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        List<PurchaseOrderItem> all = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId());
        Map<Long, PurchaseManualResultRequest.Line> wanted = new LinkedHashMap<>();
        for (PurchaseManualResultRequest.Line line : request.items()) {
            if (wanted.putIfAbsent(line.purchaseOrderItemId(), line) != null) {
                throw badRequest("같은 품목을 두 번 보냈어요: " + line.purchaseOrderItemId());
            }
        }
        if (!order.isManualQueue()) {
            if (sameManualResult(order, all, wanted, request.shippingFee())) {
                return detail(order);
            }
            throw conflict("결과를 입력할 수 있는 단골 가게 주문 대기가 아니에요 (" + order.getOrderMethod() + " · " + order.getStatus() + "): " + order.getId());
        }
        List<PurchaseOrderItem> open = all.stream().filter(line -> !line.getLineStatus().isFinished()).toList();
        Set<Long> openIds = open.stream().map(PurchaseOrderItem::getId).collect(Collectors.toSet());
        List<Long> unknown = wanted.keySet().stream().filter(id -> !openIds.contains(id)).toList();
        if (!unknown.isEmpty()) {
            throw badRequest("이 주문 대기에 없는 품목이에요: " + unknown);
        }
        List<Long> missing = openIds.stream().filter(id -> !wanted.containsKey(id)).sorted().toList();
        if (!missing.isEmpty()) {
            throw badRequest("주문 대기의 품목을 모두 보내 주세요 (주문하지 않은 품목은 수량 0): " + missing);
        }
        if (wanted.values().stream().allMatch(line -> line.qty().signum() == 0)) {
            throw badRequest("주문한 품목이 없어요. 주문하지 않았으면 발주를 취소해 주세요");
        }
        if (wanted.values().stream().anyMatch(line -> line.qty().signum() > 0 && line.unitPrice() == null)) {
            throw badRequest("주문한 품목의 단가를 넣어 주세요");
        }
        Instant orderedAt = request.orderedAt() == null ? Instant.now() : request.orderedAt().toInstant();
        if (orderedAt.isAfter(Instant.now())) {
            throw badRequest("주문 시각은 미래일 수 없습니다");
        }
        Instant now = Instant.now();
        BigDecimal subtotal = BigDecimal.ZERO;
        for (PurchaseOrderItem line : open) {
            PurchaseManualResultRequest.Line result = wanted.get(line.getId());
            if (result.qty().signum() == 0) {
                line.closeRemaining(MANUAL_NOT_ORDERED_REASON, now);
                continue;
            }
            line.recordManualResult(result.qty(), result.unitPrice());
            subtotal = subtotal.add(lineAmount(line));
        }
        BigDecimal total = request.shippingFee() == null ? subtotal : subtotal.add(request.shippingFee());
        if (total.precision() - total.scale() > MONEY_INTEGER_DIGITS) {
            throw badRequest("발주 금액이 너무 큽니다: " + total);
        }
        order.markManualOrdered(subtotal, request.shippingFee(), orderedAt);
        purchaseOrderItemRepository.flush();
        purchaseOrderRepository.flush();
        log.info("단골 가게 주문 결과 입력 storeId={} purchaseOrderId={} lines={}", storeId, order.getId(), open.size());
        return detail(order);
    }

    /** 이미 결과를 입력한 단골 가게 발주에 같은 내용을 다시 보냈는지 (주문 안 함 = 그 이유로 닫힌 줄, 그 밖은 수량 · 단가가 같은 줄) */
    private static boolean sameManualResult(PurchaseOrder order, List<PurchaseOrderItem> all,
                                            Map<Long, PurchaseManualResultRequest.Line> wanted, BigDecimal shippingFee) {
        if (order.getOrderMethod() != PurchaseOrderChannel.MANUAL || order.getStatus() != PurchaseOrderStatus.REQUESTED
                || all.isEmpty() || all.stream().anyMatch(line -> line.getApprovalId() == null)) {
            return false;   // 결과를 입력한 단골 가게 주문 대기가 아니다 (직접 발주는 줄에 승인이 없다)
        }
        boolean sameFee = shippingFee == null ? order.getShippingFee() == null
                : order.getShippingFee() != null && order.getShippingFee().compareTo(shippingFee) == 0;
        List<PurchaseOrderItem> answered = all.stream()
                .filter(line -> !(line.getLineStatus() == PurchaseOrderLineStatus.CLOSED_REMAINING
                        && QUEUE_REMOVE_REASON.equals(line.getCloseReason())))
                .toList();
        return sameFee && answered.size() == wanted.size() && answered.stream().allMatch(line -> {
            PurchaseManualResultRequest.Line result = wanted.get(line.getId());
            if (result == null) {
                return false;
            }
            if (result.qty().signum() == 0) {
                return line.getLineStatus() == PurchaseOrderLineStatus.CLOSED_REMAINING && MANUAL_NOT_ORDERED_REASON.equals(line.getCloseReason());
            }
            return line.getQuantity().compareTo(result.qty()) == 0 && line.getUnitPrice() != null && result.unitPrice() != null
                    && line.getUnitPrice().compareTo(result.unitPrice()) == 0;
        });
    }

    private static PurchaseQueueResponse.Line queueLine(PurchaseOrderItem line, InventoryItemResponse item) {
        Object optionId = line.getProductOptions() == null ? null : line.getProductOptions().get("optionId");
        return new PurchaseQueueResponse.Line(line.getId(), line.getApprovalId(), line.getItemId(), item == null ? null : item.name(),
                item == null ? null : item.unit(), line.getProductName(), line.getProductRef(), optionId == null ? null : optionId.toString(),
                line.getQuantity(), line.getUnitsPerOrder(), line.getUnitPrice(), line.getShippingFee(), lineAmount(line), line.getPurchaseUnit());
    }

    /** 주문 대기 업무 키: purchase:queue:store:{매장}:supplier:{거래처}:{만든 시각 ms} (workflow_key 64자 안) */
    private static String queueKey(Long storeId, Long supplierId) {
        return "purchase:queue:store:" + storeId + ":supplier:" + supplierId + ":" + Instant.now().toEpochMilli();
    }

    /** 품목들이 이 매장에 있고 사용 중이어야 한다. 아니면 409 (승인하지 않는다) */
    private Map<Long, InventoryItemResponse> usableItems(Long storeId, List<Long> itemIds) {
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, itemIds);
        List<String> unusable = itemIds.stream()
                .filter(id -> items.get(id) == null || !items.get(id).active())
                .map(id -> items.get(id) == null ? "품목 " + id : items.get(id).name())
                .toList();
        if (!unusable.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "없거나 사용 중지된 품목이 있어 승인할 수 없어요: " + String.join(", ", unusable));
        }
        return items;
    }

    /** 품목의 구매 단위 (purchase_unit 은 비울 수 없다). 정하지 않았으면 "개" */
    private static String purchaseUnitOf(InventoryItemResponse item) {
        String unit = item.purchaseUnit();
        return unit == null || unit.isBlank() ? "개" : unit.strip();
    }

    /** 발주 목록. statuses 가 비어 있으면 상태와 관계없이 전체. 정렬은 Pageable 로 (기본: 최근 등록순) */
    @Transactional(readOnly = true)
    public Page<PurchaseOrderSummaryResponse> getOrders(Long memberId, Long storeId, Collection<PurchaseOrderStatus> statuses,
                                                        Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        Page<PurchaseOrder> orders = statuses == null || statuses.isEmpty()
                ? purchaseOrderRepository.findByStoreId(storeId, pageable)
                : purchaseOrderRepository.findByStoreIdAndStatusIn(storeId, statuses, pageable);
        List<Long> supplierIds = orders.getContent().stream().map(PurchaseOrder::getSupplierId).distinct().toList();
        Map<Long, String> supplierNames = supplierIds.isEmpty() ? Map.of()
                : purchaseSupplierRepository.findByStoreIdAndIdIn(storeId, supplierIds).stream()
                        .collect(Collectors.toMap(PurchaseSupplier::getId, PurchaseSupplier::getName));
        return orders.map(order -> PurchaseOrderSummaryResponse.of(order, supplierNames.get(order.getSupplierId())));
    }

    /**
     * 매장 발주와 발주 줄의 마지막 변경 시각 (#412, 홈 AI 분석 자료 변경 판단용). 취소 · 완료된 발주도 포함한다.
     * 발주가 없으면 null. 읽기만 하며 매장 권한은 부르는 쪽이 확인한다.
     */
    @Transactional(readOnly = true)
    public Instant lastChangedAt(Long storeId) {
        Instant orderAt = purchaseOrderRepository.findLastChangedAt(storeId);
        Instant lineAt = purchaseOrderItemRepository.findLastChangedAt(storeId);
        if (orderAt == null) {
            return lineAt;
        }
        return lineAt != null && lineAt.isAfter(orderAt) ? lineAt : orderAt;
    }

    /**
     * 품목별 입고 예정 수량 (관리 단위, 소수 셋째 자리). 계약: 재고 현황 · 발주 필요량이 부른다 (#222).
     * 열린 발주 줄의 (주문 − 도착 합) × units_per_order. 줄 RECEIVED · REJECTED · CLOSED_REMAINING,
     * 발주 RECEIVED · CLOSED · CANCELED 는 뺀다. 결과 불명(NEEDS_CHECK) 발주는 넣는다 (빼면 같은 부족분으로 또 주문이 나갈 수 있다).
     * 입고 예정이 없거나 다른 매장 품목은 결과에서 빠진다 (0 으로 채우지 않는다). 매장 권한은 부르는 쪽이 확인한다.
     * 부르는 쪽 트랜잭션 안에서 돌아서, 재고 계산과 같은 읽기 시점을 볼 수 있다.
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> incomingQtyOf(Long storeId, Collection<Long> itemIds) {
        return incomingRows(storeId, itemIds).stream()
                .collect(Collectors.toMap(ItemIncomingQty::getItemId, row -> qty(row.getQty())));
    }

    /**
     * 입고 예정 가운데 발주의 도착 예정일이 오늘(한국 날짜)보다 앞인 양 (관리 단위). 계약: 발주 필요량이 부른다 (#222).
     * 다 오지 않았는데 도착 예정일이 지났다 = 안 올 수도 있는 양이다. 사장님이 확인하고 안 온 수량 정리(closeLine) · 발주 취소(cancel)로 끝낸다.
     * 도착 예정일이 없는 발주는 넣지 않는다. 그런 양이 없는 품목은 빠진다. 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> overdueIncomingQtyOf(Long storeId, Collection<Long> itemIds) {
        return incomingRows(storeId, itemIds).stream()
                .filter(row -> row.getOverdueQty() != null && row.getOverdueQty().signum() > 0)
                .collect(Collectors.toMap(ItemIncomingQty::getItemId, row -> qty(row.getOverdueQty())));
    }

    /**
     * 같은 거래처 · 같은 품목의 마지막 발주 단가 (관리 단위 1당, 소수 넷째 자리 HALF_UP). 계약: 발주 제안 검증의 가격 상승률 기준 (#305,
     * domain.md 발주 · 구매 5 "같은 거래처의 이력으로"). 취소한 발주는 뺀다. 그 거래처에서 산 적이 없는 품목은 빠진다. 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> lastUnitPricesOf(Long storeId, Long supplierId, Collection<Long> itemIds) {
        if (supplierId == null || itemIds == null || itemIds.isEmpty()) {
            return Map.of();
        }
        return purchaseOrderItemRepository.findLastUnitPrices(storeId, supplierId, Set.copyOf(itemIds)).stream()
                .filter(row -> row.getUnitPrice() != null)
                .collect(Collectors.toMap(PurchaseOrderItemRepository.ItemUnitPrice::getItemId,
                        row -> row.getUnitPrice().setScale(4, RoundingMode.HALF_UP)));
    }

    private List<ItemIncomingQty> incomingRows(Long storeId, Collection<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return List.of();
        }
        List<String> finishedLines = Arrays.stream(PurchaseOrderLineStatus.values()).filter(PurchaseOrderLineStatus::isFinished).map(Enum::name).toList();
        List<String> finishedOrders = Arrays.stream(PurchaseOrderStatus.values()).filter(PurchaseOrderStatus::isFinished).map(Enum::name).toList();
        return purchaseOrderItemRepository.sumIncomingByItemIds(storeId, Set.copyOf(itemIds), finishedLines, finishedOrders,
                LocalDate.now(KST));
    }

    private static BigDecimal qty(BigDecimal value) {
        return value.setScale(QTY_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 발주 줄 잔량 닫기 (#244, UF-14 미입고 잔량의 끝): 줄을 CLOSED_REMAINING 으로 끝내고 발주 상태를 다시 정한다.
     * 이미 받은 수량 · 재고는 그대로다. 닫힌 줄은 입고 예정(incomingQtyOf)에서 빠져 발주 필요량에 다시 잡힌다.
     * - 이미 닫힌 줄이면 아무것도 바꾸지 않고 지금 상세를 돌려준다 (두 번 눌러도 같은 결과, 처음 이유 · 시각 유지)
     * - 결과 불명(NEEDS_CHECK) 발주는 409: 실제로 오고 있을 수 있다 (닫으면 같은 부족분으로 또 주문이 나갈 수 있다)
     * - 다 받은 줄 · 거절된 줄은 409, 전송 전(READY_TO_SEND) 발주는 409 (취소만 된다), 없거나 다른 매장 발주 · 다른 발주의 줄은 404
     * - 아무것도 안 온 발주의 줄을 모두 닫아도 CANCELED 가 아니라 CLOSED 다 (주문했지만 안 옴. 잘못 등록이면 취소를 쓴다)
     * 입고 확정과 같은 발주 행 잠금(FOR UPDATE)을 잡아서, 동시에 들어온 입고와 섞이지 않는다.
     */
    @Transactional
    public PurchaseOrderResponse closeLine(Long memberId, Long storeId, Long purchaseOrderId, Long lineId, String reason) {
        storeService.checkOwner(memberId, storeId);
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        List<PurchaseOrderItem> lines = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId());
        PurchaseOrderItem line = lines.stream().filter(l -> l.getId().equals(lineId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "이 발주에서 해당 품목을 찾을 수 없습니다: " + lineId));
        if (line.getLineStatus() == PurchaseOrderLineStatus.CLOSED_REMAINING) {
            return detail(order);
        }
        requireNotUnknown(order);
        if (order.getStatus() == PurchaseOrderStatus.READY_TO_SEND) {
            // 정리한 품목도 그대로 전송되면 주문은 나가는데 입고는 막힌다. 전송 전에는 취소하고 다시 제안 · 승인한다
            throw conflict("아직 보내지 않은 발주는 품목을 정리할 수 없습니다. 발주를 취소해 주세요: " + order.getId());
        }
        if (line.getLineStatus().isFinished()) {
            throw conflict("이미 다 받았거나 끝난 품목이라 정리할 수 없습니다 (" + line.getLineStatus() + "): " + lineId);
        }
        line.closeRemaining(reason.strip(), Instant.now());
        order.refreshStatus(lines.stream().map(PurchaseOrderItem::getLineStatus).toList());
        purchaseOrderRepository.flush();
        log.info("발주 줄 잔량 닫기 storeId={} purchaseOrderId={} lineId={} status={}", storeId, order.getId(), lineId, order.getStatus());
        return detail(order);
    }

    /**
     * 발주 취소 (#244): 잘못 등록한 직접 발주(MANUAL) · 전송 전(READY_TO_SEND) 발주를 CANCELED 로 끝내고 모든 줄을 닫는다.
     * 실제 거래처 · 쇼핑몰 주문을 취소하지 않는다 (자동 취소는 범위 밖). 이미 보낸 API · BROWSER 주문은 400.
     * - 이미 취소된 발주면 그대로 돌려준다
     * - 결과 불명(NEEDS_CHECK) 409, 끝난 발주(RECEIVED · CLOSED) 409, 도착한 수량이 있으면 409 (남은 줄을 닫는다)
     * 줄의 close_reason 은 "발주 취소" 또는 "발주 취소: {이유}"
     */
    @Transactional
    public PurchaseOrderResponse cancel(Long memberId, Long storeId, Long purchaseOrderId, String reason) {
        storeService.checkOwner(memberId, storeId);
        // 승인 발주의 보내기를 먼저 멈춘다 (잠금 순서 실행 → 발주: 보내기 작업과 같게 해 교착을 막는다, #411 리뷰 3).
        // 보내는 중 · 결과 확인 중이면 409. 아래에서 취소할 수 없으면 트랜잭션째 되돌린다
        approvalService.stopPurchaseOrderSend(storeId, purchaseOrderId, "발주를 취소해 보내지 않았어요", Instant.now());
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() == PurchaseOrderStatus.CANCELED) {
            return detail(order);
        }
        requireNotUnknown(order);
        if (order.getStatus().isFinished()) {
            throw conflict("끝난 발주는 취소할 수 없습니다 (" + order.getStatus() + "): " + order.getId());
        }
        if (order.getOrderMethod() != PurchaseOrderChannel.MANUAL && order.getStatus() != PurchaseOrderStatus.READY_TO_SEND) {
            throw badRequest("이미 보낸 주문은 앱에서 취소할 수 없습니다. 거래처에서 취소한 뒤 안 온 수량을 정리해 주세요: " + order.getId());
        }
        List<PurchaseOrderItem> lines = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId());
        boolean anyArrived = !lines.isEmpty() && purchaseReceiptItemRepository
                .sumByPurchaseOrderItemIds(lines.stream().map(PurchaseOrderItem::getId).toList()).stream()
                .anyMatch(sum -> sum.getArrivedQty() != null && sum.getArrivedQty().signum() > 0);
        if (anyArrived) {
            throw conflict("이미 도착한 수량이 있어 취소할 수 없습니다. 안 온 수량을 정리해 주세요: " + order.getId());
        }
        String note = blankToNull(reason);
        String closeReason = note == null ? CANCEL_REASON : CANCEL_REASON + ": " + note;
        Instant now = Instant.now();
        lines.stream().filter(line -> !line.getLineStatus().isFinished()).forEach(line -> line.closeRemaining(closeReason, now));
        order.cancel();
        purchaseOrderRepository.flush();
        log.info("발주 취소 storeId={} purchaseOrderId={}", storeId, order.getId());
        return detail(order);
    }

    // ---- 승인 발주 보내기 결과 반영 (#408, PurchaseOrderSendService 가 실행 결과와 같은 트랜잭션에서 부른다) ----

    /** 이 매장 발주의 지금 상태 (없으면 404) */
    @Transactional(readOnly = true)
    public PurchaseOrderStatus statusOf(Long storeId, Long purchaseOrderId) {
        return purchaseOrderRepository.findById(purchaseOrderId).filter(o -> o.getStoreId().equals(storeId))
                .map(PurchaseOrder::getStatus)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "발주를 찾을 수 없습니다: " + purchaseOrderId));
    }

    /**
     * 거래처가 접수함 (전부 또는 일부): 보내기 전 · 결과 불명 발주 → ACCEPTED. 거절된 상품 코드(rejectedReasons 의 키)의 줄은 REJECTED
     * (입고 예정에서 빠짐), 나머지 줄은 ACCEPTED. 다른 상태면 바꾸지 않고 false
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean applySendAccepted(Long storeId, Long purchaseOrderId, String externalOrderRef, Instant orderedAt, LocalDate expectedArrival,
                                     Map<String, String> rejectedReasons, Instant now) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() != PurchaseOrderStatus.READY_TO_SEND && order.getStatus() != PurchaseOrderStatus.NEEDS_CHECK) {
            log.warn("보내기 결과를 반영하지 않음 (상태 {}): purchaseOrderId={}", order.getStatus(), purchaseOrderId);
            return false;
        }
        for (PurchaseOrderItem line : purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId())) {
            if (line.getLineStatus().isFinished()) continue;
            String reason = line.getProductRef() == null ? null : rejectedReasons.get(line.getProductRef());
            if (reason != null) {
                line.reject("거래처 거절: " + reason, now);
            } else {
                line.accept();
            }
        }
        order.markAccepted(externalOrderRef, orderedAt, expectedArrival);
        purchaseOrderRepository.flush();
        return true;
    }

    /** 보냈는데 결과를 모름: 보내기 전 발주 → NEEDS_CHECK (입고 예정에는 남는다). 다른 상태면 그대로 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markSendUnknown(Long storeId, Long purchaseOrderId) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() == PurchaseOrderStatus.READY_TO_SEND) {
            order.markNeedsCheck();
        }
    }

    /**
     * 주문이 들어가지 않은 것이 확실한 승인 발주를 취소한다: 보내기 전 · 결과 불명 → CANCELED, 끝나지 않은 줄은 닫는다 (입고 예정에서 빠짐).
     * 범위 불일치 · 품절 · 사장님이 "주문 안 됐어요"로 확인했을 때. 다른 상태면 그대로
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelUnsent(Long storeId, Long purchaseOrderId, String reason, Instant now) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() != PurchaseOrderStatus.READY_TO_SEND && order.getStatus() != PurchaseOrderStatus.NEEDS_CHECK) {
            return;
        }
        purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId()).stream()
                .filter(line -> !line.getLineStatus().isFinished())
                .forEach(line -> line.closeRemaining(CANCEL_REASON + ": " + reason, now));
        order.cancel();
        purchaseOrderRepository.flush();
    }

    /** 결과를 모르던 주문을 사장님이 "주문됐어요"로 확인함: 결과 불명 → REQUESTED. 다른 상태면 그대로 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markRequestedByOwner(Long storeId, Long purchaseOrderId, String externalOrderRef, Instant orderedAt) {
        PurchaseOrder order = lockOrder(storeId, purchaseOrderId);
        if (order.getStatus() == PurchaseOrderStatus.NEEDS_CHECK) {
            order.markRequested(externalOrderRef, orderedAt);
        }
    }

    private PurchaseOrder lockOrder(Long storeId, Long purchaseOrderId) {
        return purchaseOrderRepository.findByIdAndStoreIdForUpdate(purchaseOrderId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "발주를 찾을 수 없습니다: " + purchaseOrderId));
    }

    /** 결과 불명 발주는 닫거나 취소하지 않는다 (먼저 거래처 주문 내역을 확인한다) */
    private static void requireNotUnknown(PurchaseOrder order) {
        if (order.getStatus() == PurchaseOrderStatus.NEEDS_CHECK) {
            throw conflict("주문 결과를 먼저 확인해 주세요. 결과가 불명확한 발주는 정리하거나 취소할 수 없습니다: " + order.getId());
        }
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    /** 발주 상세 (줄별 주문 · 도착 · 정상 · 남은 수량). 없거나 다른 매장 발주면 404 */
    @Transactional(readOnly = true)
    public PurchaseOrderResponse getOrder(Long memberId, Long storeId, Long purchaseOrderId) {
        storeService.checkOwner(memberId, storeId);
        PurchaseOrder order = purchaseOrderRepository.findByIdAndStoreId(purchaseOrderId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "발주를 찾을 수 없습니다: " + purchaseOrderId));
        return detail(order);
    }

    /** 발주 상세 (매장 권한은 부르는 쪽이 이미 확인했을 때, #408 주문서 응답) */
    @Transactional(readOnly = true)
    public PurchaseOrderResponse getOrderUnchecked(Long storeId, Long purchaseOrderId) {
        PurchaseOrder order = purchaseOrderRepository.findByIdAndStoreId(purchaseOrderId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "발주를 찾을 수 없습니다: " + purchaseOrderId));
        return detail(order);
    }

    private PurchaseOrderResponse detail(PurchaseOrder order) {
        String supplierName = purchaseSupplierRepository.findById(order.getSupplierId()).map(PurchaseSupplier::getName).orElse(null);
        List<PurchaseOrderItem> lines = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId());
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(order.getStoreId(),
                lines.stream().map(PurchaseOrderItem::getItemId).toList());
        return detail(order, supplierName, lines, items);
    }

    private PurchaseOrderResponse detail(PurchaseOrder order, String supplierName, List<PurchaseOrderItem> lines,
                                         Map<Long, InventoryItemResponse> items) {
        Map<Long, LineReceiptSum> sums = lines.isEmpty() ? Map.of()
                : purchaseReceiptItemRepository.sumByPurchaseOrderItemIds(lines.stream().map(PurchaseOrderItem::getId).toList())
                        .stream().collect(Collectors.toMap(LineReceiptSum::getPurchaseOrderItemId, Function.identity()));
        List<PurchaseOrderResponse.Line> lineResponses = new ArrayList<>();
        for (PurchaseOrderItem line : lines) {
            LineReceiptSum sum = sums.get(line.getId());
            lineResponses.add(PurchaseOrderResponse.Line.of(line, items.get(line.getItemId()),
                    sum == null ? BigDecimal.ZERO : sum.getArrivedQty(),
                    sum == null ? BigDecimal.ZERO : sum.getNormalQty(),
                    sum == null ? BigDecimal.ZERO : sum.getDamagedQty(),
                    sum == null ? BigDecimal.ZERO : sum.getWrongQty()));
        }
        return PurchaseOrderResponse.of(order, supplierName, lineResponses);
    }

    /** supplierId 가 있으면 이 매장 거래처여야 한다 (아니면 400). 이름이면 같은 이름을 찾고 없으면 만든다 */
    private PurchaseSupplier resolveSupplier(Long storeId, PurchaseOrderCreateRequest request) {
        if (request.supplierId() != null) {
            return purchaseSupplierRepository.findByIdAndStoreId(request.supplierId(), storeId)
                    .orElseThrow(() -> badRequest("이 매장의 거래처가 아닙니다: " + request.supplierId()));
        }
        String name = blankToNull(request.supplierName());
        if (name == null) {
            throw badRequest("거래처(supplierId 또는 supplierName)를 입력하세요");
        }
        return purchaseSupplierRepository.findFirstByStoreIdAndNameOrderByIdAsc(storeId, name)
                .orElseGet(() -> {
                    PurchaseSupplier created = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.manual(storeId, name));
                    log.info("거래처 등록 storeId={} supplierId={}", storeId, created.getId());
                    return created;
                });
    }

    /** MANUAL:{storeId}:{Idempotency-Key}. 키는 전역 UNIQUE 라 매장 번호를 넣어 다른 매장의 같은 키와 겹치지 않게 한다 */
    private String manualKey(Long storeId, String idempotencyKey) {
        String clientKey = idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString() : idempotencyKey.strip();
        String key = MANUAL_KEY_PREFIX + storeId + ":" + clientKey;
        if (key.length() > WORKFLOW_KEY_LENGTH) {
            int max = WORKFLOW_KEY_LENGTH - (key.length() - clientKey.length());
            throw badRequest("Idempotency-Key 는 " + max + "자 이하여야 합니다");
        }
        return key;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * 저장 전 줄 값. unitsPerOrder · purchaseUnit 은 요청 값, 없으면 품목의 포장 크기 · 구매 단위 사본.
     * amount = 수량 × 단가 (원 단위 아래 둘째 자리 반올림)
     */
    private record LineDraft(Long itemId, BigDecimal quantity, BigDecimal unitsPerOrder, BigDecimal unitPrice,
                             String productName, String productRef, String purchaseUnit, BigDecimal amount) {

        static LineDraft of(PurchaseOrderCreateRequest.Line line, InventoryItemResponse item) {
            BigDecimal units = line.unitsPerOrder() != null ? line.unitsPerOrder() : item.packSize();
            if (units == null) {
                throw badRequest("포장 환산(unitsPerOrder)을 입력하세요. 품목에 포장 크기가 없습니다: " + line.itemId());
            }
            String purchaseUnit = blankToNull(line.purchaseUnit()) != null ? line.purchaseUnit().strip() : blankToNull(item.purchaseUnit());
            if (purchaseUnit == null) {
                throw badRequest("구매 단위(purchaseUnit)를 입력하세요. 품목에 구매 단위가 없습니다: " + line.itemId());
            }
            BigDecimal amount = line.quantity().multiply(line.unitPrice()).setScale(2, RoundingMode.HALF_UP);
            return new LineDraft(line.itemId(), line.quantity(), units, line.unitPrice(), line.productName().strip(),
                    blankToNull(line.productRef()), purchaseUnit, amount);
        }
    }
}
