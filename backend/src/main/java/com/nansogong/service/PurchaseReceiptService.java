package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.PurchaseOrderResponse;
import com.nansogong.dto.PurchaseReceiptRequest;
import com.nansogong.dto.PurchaseReceiptResponse;
import com.nansogong.dto.ReceiptCostLine;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderItem;
import com.nansogong.model.PurchaseReceiptItem;
import com.nansogong.repository.PurchaseOrderItemRepository;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository.LineReceiptSum;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 입고 확정 (UF-14 1 ~ 3): 도착분을 정상 · 파손 · 오배송으로 나눠 남기고, **정상 수량만** 재고에 더한다.
 * 한 트랜잭션: 발주 잠금 → 검증 → 입고 확인 저장 → 줄 · 발주 상태 갱신 → 재고 장부 RECEIPT (InventoryStockService.recordReceipt)
 * → 단가 이력 RECEIPT_PRICE (MenuCostService.recordReceiptCosts).
 * 하나라도 틀리면 전부 400 이고 아무것도 저장하지 않는다. 정정 요청 · 보류 수량 후속 처리(UF-14 4 ~ 8)는 범위 밖이다.
 *
 * TODO(예외): 공용 BusinessException · GlobalExceptionHandler 가 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseReceiptService {

    /** receipt_item.idempotency_key 가 VARCHAR(100) 이라, RECEIPT: · 뒤의 :{발주 줄 번호(최대 19자리)} 를 빼고 남는 길이 */
    private static final int MAX_CLIENT_KEY_LENGTH = 100 - "RECEIPT:".length() - 1 - 19;

    private final StoreService storeService;
    private final InventoryItemService inventoryItemService;
    private final InventoryStockService inventoryStockService;
    private final MenuCostService menuCostService;
    private final PurchaseOrderRepository purchaseOrderRepository;
    private final PurchaseOrderItemRepository purchaseOrderItemRepository;
    private final PurchaseReceiptItemRepository purchaseReceiptItemRepository;

    /**
     * 입고 확정. idempotencyKey(Idempotency-Key 헤더)가 같은 재요청이면 새로 저장하지 않고 처음 입고 확인으로 결과를 만든다.
     * 없으면 서버가 만든다 (중복을 막지 못한다). 같은 키를 다른 줄 구성으로 다시 쓰면 409.
     * 발주 행을 잠그므로 같은 발주의 확정은 차례로 처리된다 (남은 수량 검사 · 재요청 확인이 어긋나지 않는다).
     */
    @Transactional
    public PurchaseReceiptResponse confirm(Long memberId, Long storeId, Long purchaseOrderId, PurchaseReceiptRequest request,
                                           String idempotencyKey) {
        storeService.checkOwner(memberId, storeId);
        String clientKey = clientKey(idempotencyKey);
        PurchaseOrder order = purchaseOrderRepository.findByIdAndStoreIdForUpdate(purchaseOrderId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "발주를 찾을 수 없습니다: " + purchaseOrderId));
        Map<Long, PurchaseOrderItem> lines = purchaseOrderItemRepository.findByPurchaseOrderIdOrderById(order.getId()).stream()
                .collect(Collectors.toMap(PurchaseOrderItem::getId, Function.identity()));
        Set<Long> requestedLineIds = requireOwnLines(request, lines);

        // 재요청: 이 키로 이 발주에 저장한 입고 확인이 있으면 처음 결과를 돌려준다.
        // 요청 줄만이 아니라 발주의 모든 줄에서 찾아야 [A, B] 뒤 [A] · [A] 뒤 [B] 같은 다른 구성을 409 로 막을 수 있다
        Set<String> keys = lines.keySet().stream().map(id -> PurchaseReceiptItem.key(clientKey, id))
                .collect(Collectors.toSet());
        List<PurchaseReceiptItem> existing = purchaseReceiptItemRepository.findByIdempotencyKeyIn(keys);
        if (!existing.isEmpty()) {
            Set<Long> existingLineIds = existing.stream().map(PurchaseReceiptItem::getPurchaseOrderItemId).collect(Collectors.toSet());
            if (!existingLineIds.equals(requestedLineIds)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key 가 다른 줄 구성의 입고 확정에 이미 쓰였습니다");
            }
            if (!sameQuantities(existing, request)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key 가 다른 수량의 입고 확정에 이미 쓰였습니다");
            }
            log.info("입고 확정 재요청 무시 storeId={} purchaseOrderId={}", storeId, order.getId());
            List<PurchaseReceiptItem> sorted = existing.stream().sorted(Comparator.comparing(PurchaseReceiptItem::getId)).toList();
            return response(order, lines, sorted, true);
        }

        if (order.getStatus().isFinished()) {
            throw badRequest("더 입고할 수 없는 발주입니다 (" + order.getStatus() + "): " + order.getId());
        }
        if (order.isManualQueue()) {
            // 단골 가게 주문 대기는 단가가 없을 수 있다. 실제로 주문한 수량 · 단가를 먼저 입력해야 입고 단가를 남길 수 있다 (#423)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "단골 가게 주문 결과를 먼저 입력해 주세요: " + order.getId());
        }
        Map<Long, BigDecimal> arrivedSoFar = arrivedTotals(lines.keySet());
        Instant confirmedAt = Instant.now();
        List<PurchaseReceiptItem> receipts = new ArrayList<>();
        for (PurchaseReceiptRequest.Line req : request.lines()) {   // 전부 검사한 뒤에 저장한다
            receipts.add(validate(req, lines.get(req.purchaseOrderItemId()), arrivedSoFar, clientKey, confirmedAt));
        }
        purchaseReceiptItemRepository.saveAllAndFlush(receipts);

        for (PurchaseReceiptItem receipt : receipts) {
            PurchaseOrderItem line = lines.get(receipt.getPurchaseOrderItemId());
            line.applyReceipt(arrivedSoFar.getOrDefault(line.getId(), BigDecimal.ZERO).add(receipt.getArrivedQty()));
        }
        order.refreshStatus(lines.values().stream().map(PurchaseOrderItem::getLineStatus).toList());

        List<ReceiptCostLine> costs = new ArrayList<>();
        for (PurchaseReceiptItem receipt : receipts) {
            PurchaseOrderItem line = lines.get(receipt.getPurchaseOrderItemId());
            BigDecimal stockQty = stockQty(receipt, line);
            if (stockQty.signum() > 0) {   // 정상 수량이 0 인 줄은 입고 확인만 남기고 재고는 그대로
                inventoryStockService.recordReceipt(storeId, line.getItemId(), receipt.getId(), stockQty, stockUnitCost(line),
                        receipt.getArrivedAt());
                costs.add(new ReceiptCostLine(line.getItemId(), receipt.getId(), stockUnitCost(line), stockQty));
            }
        }
        // 같은 단가를 단가 이력에 입고 단가로 남겨 메뉴 원가가 따라가게 한다 (#314). 적용 시작은 확정 시각
        menuCostService.recordReceiptCosts(storeId, costs, confirmedAt);
        log.info("입고 확정 storeId={} purchaseOrderId={} lines={} status={}", storeId, order.getId(), receipts.size(), order.getStatus());
        return response(order, lines, receipts, false);
    }

    /** 요청 줄이 모두 이 발주의 줄이고 서로 겹치지 않아야 한다. 아니면 400 */
    private Set<Long> requireOwnLines(PurchaseReceiptRequest request, Map<Long, PurchaseOrderItem> lines) {
        Set<Long> ids = new LinkedHashSet<>();
        for (PurchaseReceiptRequest.Line req : request.lines()) {
            if (!lines.containsKey(req.purchaseOrderItemId())) {
                throw badRequest("이 발주의 줄이 아닙니다: " + req.purchaseOrderItemId());
            }
            if (!ids.add(req.purchaseOrderItemId())) {
                throw badRequest("같은 줄이 두 번 들어 있습니다: " + req.purchaseOrderItemId());
            }
        }
        return ids;
    }

    /**
     * 재요청이 처음 확정과 같은 수량인지: 줄마다 도착 · 정상 · 파손 · 오배송 (파손 · 오배송을 비우면 0).
     * 도착 시각 · 소비기한 · 메모는 비교하지 않는다 (도착 시각을 비우면 서버가 확정 시각으로 채워서, 같은 요청이어도 저장값과 다르다)
     */
    private static boolean sameQuantities(List<PurchaseReceiptItem> existing, PurchaseReceiptRequest request) {
        Map<Long, PurchaseReceiptRequest.Line> byLine = request.lines().stream()
                .collect(Collectors.toMap(PurchaseReceiptRequest.Line::purchaseOrderItemId, Function.identity()));
        return existing.stream().allMatch(saved -> {
            PurchaseReceiptRequest.Line req = byLine.get(saved.getPurchaseOrderItemId());
            return same(saved.getArrivedQty(), req.arrivedQty())
                    && same(saved.getNormalQty(), req.normalQty())
                    && same(saved.getDamagedQty(), req.damagedQty() == null ? BigDecimal.ZERO : req.damagedQty())
                    && same(saved.getWrongQty(), req.wrongQty() == null ? BigDecimal.ZERO : req.wrongQty());
        });
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) == 0;
    }

    /** 줄 하나 검사: 도착 = 정상 + 파손 + 오배송, 도착 ≤ 남은 수량(주문 − 이전 도착 합), 도착 시각은 미래 아님 */
    private PurchaseReceiptItem validate(PurchaseReceiptRequest.Line req, PurchaseOrderItem line, Map<Long, BigDecimal> arrivedSoFar,
                                         String clientKey, Instant confirmedAt) {
        Long lineId = line.getId();
        if (line.getLineStatus().isFinished()) {
            throw badRequest("더 입고할 수 없는 줄입니다 (" + line.getLineStatus() + "): " + lineId);
        }
        BigDecimal damaged = req.damagedQty() == null ? BigDecimal.ZERO : req.damagedQty();
        BigDecimal wrong = req.wrongQty() == null ? BigDecimal.ZERO : req.wrongQty();
        if (req.normalQty().add(damaged).add(wrong).compareTo(req.arrivedQty()) != 0) {
            throw badRequest("도착 수량은 정상 + 파손 + 오배송과 같아야 합니다: 줄 " + lineId);
        }
        BigDecimal remaining = line.getQuantity().subtract(arrivedSoFar.getOrDefault(lineId, BigDecimal.ZERO));
        if (req.arrivedQty().compareTo(remaining) > 0) {
            throw badRequest("남은 수량(" + remaining.stripTrailingZeros().toPlainString() + ")보다 많이 받을 수 없습니다: 줄 " + lineId);
        }
        Instant arrivedAt = req.arrivedAt() == null ? null : req.arrivedAt().toInstant();
        if (arrivedAt != null && arrivedAt.isAfter(confirmedAt)) {
            throw badRequest("도착 시각은 미래일 수 없습니다: 줄 " + lineId);
        }
        String note = req.issueNote() == null || req.issueNote().isBlank() ? null : req.issueNote().strip();
        return PurchaseReceiptItem.confirm(line, req.normalQty(), damaged, wrong, arrivedAt, req.expiryDate(), confirmedAt,
                PurchaseReceiptItem.key(clientKey, lineId), note);
    }

    private Map<Long, BigDecimal> arrivedTotals(Set<Long> lineIds) {
        return purchaseReceiptItemRepository.sumByPurchaseOrderItemIds(lineIds).stream()
                .collect(Collectors.toMap(LineReceiptSum::getPurchaseOrderItemId, LineReceiptSum::getArrivedQty));
    }

    /** 재고에 더할 양 (관리 단위) = 정상 수량 × 발주 당시 포장 환산. 장부 칸이 소수 셋째 자리라 반올림한다 */
    private static BigDecimal stockQty(PurchaseReceiptItem receipt, PurchaseOrderItem line) {
        return receipt.getNormalQty().multiply(line.getUnitsPerOrder()).setScale(3, RoundingMode.HALF_UP);
    }

    /** 재고 장부 단가 (관리 단위 1당) = 발주 단가 ÷ 발주 당시 포장 환산. 장부 칸이 소수 넷째 자리라 반올림한다 */
    private static BigDecimal stockUnitCost(PurchaseOrderItem line) {
        return line.getUnitPrice().divide(line.getUnitsPerOrder(), 4, RoundingMode.HALF_UP);
    }

    /** 결과: 줄마다 입고 확인 + 재고에 더한 양 + 지금 줄 상태 · 남은 수량 */
    private PurchaseReceiptResponse response(PurchaseOrder order, Map<Long, PurchaseOrderItem> lines,
                                             List<PurchaseReceiptItem> receipts, boolean replayed) {
        Set<Long> itemIds = new HashSet<>();
        lines.values().forEach(line -> itemIds.add(line.getItemId()));
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(order.getStoreId(), itemIds);
        Map<Long, BigDecimal> arrived = arrivedTotals(lines.keySet());
        List<PurchaseReceiptResponse.Line> result = receipts.stream()
                .map(receipt -> {
                    PurchaseOrderItem line = lines.get(receipt.getPurchaseOrderItemId());
                    InventoryItemResponse item = items.get(line.getItemId());
                    ItemUnit unit = item == null ? null : item.unit();
                    BigDecimal remaining = PurchaseOrderResponse.Line.remaining(line, arrived.getOrDefault(line.getId(), BigDecimal.ZERO));
                    return PurchaseReceiptResponse.Line.of(receipt, line.getItemId(), stockQty(receipt, line), unit,
                            line.getLineStatus(), remaining);
                })
                .toList();
        return new PurchaseReceiptResponse(order.getId(), order.getStatus(), replayed, result);
    }

    private String clientKey(String idempotencyKey) {
        String clientKey = idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString() : idempotencyKey.strip();
        if (clientKey.length() > MAX_CLIENT_KEY_LENGTH) {
            throw badRequest("Idempotency-Key 는 " + MAX_CLIENT_KEY_LENGTH + "자 이하여야 합니다");
        }
        return clientKey;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
