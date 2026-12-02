package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.PurchaseOrderCreateRequest;
import com.nansogong.dto.PurchaseOrderResponse;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.model.PurchaseOrder;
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
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 직접 발주 등록 · 조회 (UF-13 직접 주문 등록, 구현-3-9 ~ 3-14 중 최소 범위).
 * 사장님이 밖에서 이미 주문한 내용을 남긴다: 발주 REQUESTED · 줄 ORDERED · 결제 UNKNOWN (앱이 결제를 확인하지 않음).
 * 모든 메서드는 맨 앞에서 StoreService.checkOwner 로 내 매장인지 확인한다 (남의 매장이면 403).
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
    /** 관리 단위 수량 소수 자리 (DECIMAL(19,3)) */
    private static final int QTY_SCALE = 3;
    /** 도착 예정일(날짜)을 비교하는 기준 시간대 */
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final StoreService storeService;
    private final InventoryItemService inventoryItemService;
    private final PurchaseSupplierRepository purchaseSupplierRepository;
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final PurchaseOrderItemRepository purchaseOrderItemRepository;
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
     * 다 오지 않았는데 도착 예정일이 지났다 = 안 올 수도 있는 양이다. 사장님이 확인하고 잔량 닫기 · 취소(#162 P7)로 정리한다.
     * 도착 예정일이 없는 발주는 넣지 않는다. 그런 양이 없는 품목은 빠진다. 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> overdueIncomingQtyOf(Long storeId, Collection<Long> itemIds) {
        return incomingRows(storeId, itemIds).stream()
                .filter(row -> row.getOverdueQty() != null && row.getOverdueQty().signum() > 0)
                .collect(Collectors.toMap(ItemIncomingQty::getItemId, row -> qty(row.getOverdueQty())));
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

    /** 발주 상세 (줄별 주문 · 도착 · 정상 · 남은 수량). 없거나 다른 매장 발주면 404 */
    @Transactional(readOnly = true)
    public PurchaseOrderResponse getOrder(Long memberId, Long storeId, Long purchaseOrderId) {
        storeService.checkOwner(memberId, storeId);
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
