package com.nansogong.service;

import com.nansogong.dto.InventoryStockAdjustmentRequest;
import com.nansogong.dto.InventoryStockCountRequest;
import com.nansogong.dto.InventoryStockCountResponse;
import com.nansogong.dto.InventoryStockResponse;
import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.dto.InventoryTransactionResponse;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.InventoryStockCountType;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.InventoryTransactionRepository.ItemLastChange;
import com.nansogong.repository.InventoryTransactionRepository.ItemQtySum;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 재고 수량: 초기 재고 · 실사 · 폐기 · 손실 기록과 추정 재고 계산 (구현-3-2, 3-4, 3-5, 3-6, UF-09 ~ 11).
 * 규칙은 docs/rules/domain.md 재고 계산.
 * 기록하는 메서드는 모두 품목 행을 잠그고 확인한다 → 같은 품목에 동시에 요청이 와도 확인과 저장이 섞이지 않는다.
 * 화면용 메서드는 맨 앞에서 StoreService.checkOwner 로 내 매장인지 확인한다 (남의 매장이면 403, docs/rules/db.md 매장 분리).
 * 입고 반영(recordReceipt) · 품목별 지금 재고(currentStocks)는 서버 안 계약이라 checkOwner 를 하지 않는다.
 *
 * 폐기 · 손실의 단가는 메뉴 쪽 단가 이력(MenuCostService.unitCostsAt)에서 발생 시각 기준으로 가져온다.
 *
 * TODO(예외): 공용 BusinessException · GlobalExceptionHandler 가 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryStockService {

    /** 폐기 · 손실 중복 방지 키 앞부분. 판매 차감(SALE:) · 취소 환원(CANCEL:) 키와 겹치지 않게 한다 */
    private static final String ADJUSTMENT_KEY_PREFIX = "ADJUST:";
    /** idempotency_key 칸이 VARCHAR(100) 이라 앞부분(ADJUST:)을 빼고 남는 길이 */
    private static final int MAX_CLIENT_KEY_LENGTH = 100 - ADJUSTMENT_KEY_PREFIX.length();

    private final StoreService storeService;
    private final InventoryItemRepository inventoryItemRepository;
    private final InventoryStockCountRepository inventoryStockCountRepository;
    private final InventoryTransactionRepository inventoryTransactionRepository;
    /** 단가 이력 (메뉴 쪽). MenuCostService 는 이 서비스를 부르지 않으므로 생성자로 바로 받는다 */
    private final MenuCostService menuCostService;
    /** 입고 예정 (발주 쪽 계약 incomingQtyOf, #222). 발주 서비스는 이 서비스를 부르지 않아서 순환이 없다 */
    private final PurchaseOrderService purchaseOrderService;

    /** 초기 재고 입력. 품목당 한 번만 (다시 넣으면 409, 이후 수정은 실사로) */
    @Transactional
    public InventoryStockCountResponse setInitialStock(Long memberId, Long storeId, Long itemId,
                                                       InventoryStockCountRequest request) {
        storeService.checkOwner(memberId, storeId);
        lockActiveItem(storeId, itemId, "초기 재고를 입력할");
        Instant countedAt = notFuture(request.countedAt(), "기준 일시");
        if (inventoryStockCountRepository.existsByItemIdAndCountType(itemId, InventoryStockCountType.INITIAL)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "초기 재고가 이미 있습니다. 수량을 고치려면 실사를 등록하세요: " + itemId);
        }
        InventoryStockCount initial = InventoryStockCount.initial(storeId, itemId, request.countedQty(), countedAt, request.memo());
        inventoryStockCountRepository.saveAndFlush(initial);
        log.info("초기 재고 입력 storeId={} itemId={} stockCountId={}", storeId, itemId, initial.getId());
        return InventoryStockCountResponse.from(initial);
    }

    /**
     * 실사 등록 (UF-11 3A). 그 시각의 추정 재고를 서버가 계산해 함께 남기고, 실제 수량이 새 기준점이 된다.
     * 가장 최근 기준점보다 뒤 시각이어야 한다 (같은 시각 409, 앞 시각 400).
     */
    @Transactional
    public InventoryStockCountResponse recordCount(Long memberId, Long storeId, Long itemId, InventoryStockCountRequest request) {
        storeService.checkOwner(memberId, storeId);
        lockActiveItem(storeId, itemId, "실사를 등록할");
        Instant countedAt = notFuture(request.countedAt(), "실사 일시");
        InventoryStockCount latest = requireAfterLatestBase(itemId, countedAt, "실사 일시", true);
        BigDecimal estimated = latest.getCountedQty().add(changeBetween(itemId, latest.getCountedAt(), countedAt));

        InventoryStockCount count = InventoryStockCount.count(storeId, itemId, estimated, request.countedQty(), countedAt, request.memo());
        inventoryStockCountRepository.saveAndFlush(count);
        log.info("실사 등록 storeId={} itemId={} stockCountId={}", storeId, itemId, count.getId());
        return InventoryStockCountResponse.from(count);
    }

    /**
     * 폐기 · 손실 등록 (UF-11 3B). 줄어든 양을 장부에 음수로 기록한다.
     * idempotencyKey(Idempotency-Key 헤더)가 같은 재요청이면 새로 기록하지 않고 처음 기록을 돌려준다. 없으면 서버가 만든다.
     * 단가(unit_cost)는 발생 시각의 관리 단위 단가 사본이다. 단가 기록이 없으면 비워 두고 기록은 그대로 한다 (domain.md 재고 계산 15).
     */
    @Transactional
    public InventoryTransactionResponse recordAdjustment(Long memberId, Long storeId, Long itemId,
                                                         InventoryStockAdjustmentRequest request, String idempotencyKey) {
        storeService.checkOwner(memberId, storeId);
        lockActiveItem(storeId, itemId, "폐기 · 손실을 등록할");
        String clientKey = idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString() : idempotencyKey.strip();
        if (clientKey.length() > MAX_CLIENT_KEY_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key 는 " + MAX_CLIENT_KEY_LENGTH + "자 이하여야 합니다");
        }
        String key = ADJUSTMENT_KEY_PREFIX + clientKey;
        var existing = inventoryTransactionRepository.findByIdempotencyKeyAndItemId(key, itemId);
        if (existing.isPresent()) {
            log.info("폐기 · 손실 재요청 무시 storeId={} itemId={} txnId={}", storeId, itemId, existing.get().getId());
            return InventoryTransactionResponse.from(existing.get());
        }
        Instant occurredAt = notFuture(request.occurredAt(), "발생 시각");
        requireAfterLatestBase(itemId, occurredAt, "발생 시각", false);
        BigDecimal unitCost = menuCostService.unitCostsAt(storeId, List.of(itemId), occurredAt).get(itemId);

        InventoryTransaction txn = InventoryTransaction.adjustment(storeId, itemId, request.type().toTransactionType(),
                request.qty().negate(), unitCost, occurredAt, key, request.memo());
        inventoryTransactionRepository.saveAndFlush(txn);
        log.info("{} 등록 storeId={} itemId={} txnId={} unitCost={}", request.type(), storeId, itemId, txn.getId(),
                unitCost == null ? null : unitCost.toPlainString());
        return InventoryTransactionResponse.from(txn);
    }

    // ─── 다른 도메인이 부르는 메서드 (docs/rules/domain.md 도메인 사이 메서드 계약) ───

    /**
     * 입고 반영 (발주 · 입고 도메인이 입고 확정 트랜잭션 안에서 부른다). 장부에 RECEIPT 를 +qty 로 기록한다.
     * 서버 안 계약이라 checkOwner 를 하지 않는다 (부르는 쪽이 이미 했다).
     * - qty 는 관리 단위 (구매 단위 환산은 부르는 쪽이 한다). 0 이하 · null · 소수 넷째 자리 이상이면 400
     * - unitCost 는 관리 단위 1당 단가 (부르는 쪽이 계산). null 이면 비워 둔다. 음수 · DECIMAL(19,4) 초과면 400
     * - 품목이 없거나 이 매장 것이 아니면 400. 사용 중지 품목 · 초기 재고 없는 품목도 받는다
     *   (장부는 남기고, 기준점 이전 기록은 재고 계산에서 빠진다: 판매 차감과 같은 규칙)
     * - 키 RECEIPT:{receiptItemId}. 같은 입고 확인으로 다시 부르면 새로 쓰지 않고 처음 기록을 돌려준다
     * 입고 확인 행과 장부가 따로 커밋되지 않게, 부르는 쪽 트랜잭션 안에서만 부를 수 있다 (밖이면 IllegalTransactionStateException).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public InventoryTransactionResponse recordReceipt(Long storeId, Long itemId, Long receiptItemId, BigDecimal qty,
                                                      BigDecimal unitCost, Instant occurredAt) {
        if (qty == null || qty.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "입고 수량은 0보다 커야 합니다: " + qty);
        }
        if (qty.stripTrailingZeros().scale() > 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "입고 수량은 소수 셋째 자리까지입니다: " + qty);
        }
        if (receiptItemId == null || occurredAt == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "입고 확인 번호와 발생 시각이 필요합니다");
        }
        if (unitCost != null && (unitCost.signum() < 0 || unitCost.stripTrailingZeros().scale() > 4
                || unitCost.precision() - unitCost.scale() > 15)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "입고 단가는 0 이상, 소수 넷째 자리 · 정수 15자리까지입니다: " + unitCost);
        }
        if (inventoryItemRepository.findByIdAndStoreId(itemId, storeId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 매장의 품목이 아닙니다: " + itemId);
        }
        String key = InventoryTransaction.receiptKey(receiptItemId);
        var existing = inventoryTransactionRepository.findByIdempotencyKeyAndItemId(key, itemId);
        if (existing.isPresent()) {
            log.info("입고 재반영 무시 storeId={} itemId={} txnId={}", storeId, itemId, existing.get().getId());
            return InventoryTransactionResponse.from(existing.get());
        }
        InventoryTransaction txn = InventoryTransaction.receipt(storeId, itemId, receiptItemId, qty, unitCost, occurredAt);
        inventoryTransactionRepository.saveAndFlush(txn);
        log.info("입고 반영 storeId={} itemId={} receiptItemId={} txnId={}", storeId, itemId, receiptItemId, txn.getId());
        return InventoryTransactionResponse.from(txn);
    }

    /**
     * 추정 재고 = at 시각 이하 가장 최근 기준점 수량 + (기준 시각 초과 ~ at 이하) 장부 변동 합. 기준점이 없으면 미설정.
     * at 이 없으면 지금. 실사 · 폐기를 저장하기 전에 "그 시각에 얼마로 계산되는지" 미리 보여 줄 때도 쓴다.
     */
    @Transactional(readOnly = true)
    public InventoryStockResponse getStock(Long memberId, Long storeId, Long itemId, OffsetDateTime at) {
        storeService.checkOwner(memberId, storeId);
        InventoryItem item = inventoryItemRepository.findByIdAndStoreId(itemId, storeId)
                .orElseThrow(() -> itemNotFound(itemId));
        Instant asOf = at == null ? Instant.now() : at.toInstant();
        return inventoryStockCountRepository.findFirstByItemIdAndCountedAtLessThanEqualOrderByCountedAtDesc(itemId, asOf)
                .map(base -> InventoryStockResponse.of(itemId, item.getUnit(), base,
                        changeBetween(itemId, base.getCountedAt(), asOf), asOf))
                .orElseGet(() -> InventoryStockResponse.notInitialized(itemId, item.getUnit(), asOf));
    }

    /**
     * 재고 현황 목록 (구현-3-4, UF-10): 품목별 추정 재고 · 상태 · 최근 실사 / 변동 시각. 이름 순 (Pageable 의 정렬은 쓰지 않는다).
     * name 은 부분 검색, active 가 없으면 사용 여부와 관계없이 전체, statuses 가 비어 있으면 상태와 관계없이 전체.
     * 상태는 계산해야 알 수 있어서 매장 품목을 모두 계산한 뒤 거르고 페이지로 자른다 (매장 품목 수가 수백 개 이하라고 가정).
     * 품목 수와 관계없이 DB 조회는 5번이다 (품목 · 기준점 · 변동 합 · 마지막 변동 · 입고 예정).
     * REPEATABLE_READ: 5번의 조회가 같은 DB 상태를 본다. 기본(READ COMMITTED)이면 조회 사이에 저장된 실사 때문에
     * 기준점은 옛 실사, 변동 합은 새 실사 기준으로 계산되어 어느 시점에도 없던 수량이 나올 수 있다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<InventoryStockSummaryResponse> getStockSummaries(Long memberId, Long storeId, String name, Boolean active,
                                                                 Collection<InventoryStockStatus> statuses, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        String keyword = name == null ? "" : name.strip();
        List<InventoryItem> items = active == null
                ? inventoryItemRepository.findByStoreIdAndNameContainingIgnoreCaseOrderByNameAscIdAsc(storeId, keyword)
                : inventoryItemRepository.findByStoreIdAndActiveAndNameContainingIgnoreCaseOrderByNameAscIdAsc(storeId, active, keyword);
        List<InventoryStockSummaryResponse> filtered = summariesOf(storeId, items).stream()
                .filter(summary -> statuses == null || statuses.isEmpty() || statuses.contains(summary.status()))
                .toList();

        int from = (int) Math.min(pageable.getOffset(), filtered.size());
        int to = Math.min(from + pageable.getPageSize(), filtered.size());
        return new PageImpl<>(filtered.subList(from, to), pageable, filtered.size());
    }

    /**
     * 매장의 사용 중 품목 재고 현황 (재고 부족 알림 작업용, #142). 서버 작업이 불러서 소유 확인이 없다.
     * 계산 · 상태는 재고 현황 목록(getStockSummaries)과 같다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<InventoryStockSummaryResponse> activeStockSummaries(Long storeId) {
        return summariesOf(storeId, inventoryItemRepository.findByStoreIdAndActiveAndNameContainingIgnoreCaseOrderByNameAscIdAsc(storeId, true, ""));
    }

    /**
     * 품목들의 지금 추정 재고 · 입고 예정 · 상태. 품목 수와 관계없이 DB 조회는 4번 (기준점 · 변동 합 · 마지막 변동 · 입고 예정).
     * 부르는 쪽의 REPEATABLE_READ 트랜잭션 안에서 함께 읽어서, 입고 확정 직후 같은 양을 재고와 입고 예정에 두 번 세지 않는다
     */
    private List<InventoryStockSummaryResponse> summariesOf(Long storeId, List<InventoryItem> items) {
        Instant asOf = Instant.now();
        ZonedDateTime now = asOf.atZone(ZoneId.of("Asia/Seoul"));   // 소진 예상일을 셀 지금 (#118)
        Map<Long, BigDecimal> incomingByItem = purchaseOrderService.incomingQtyOf(storeId, items.stream().map(InventoryItem::getId).toList());
        Map<Long, InventoryStockCount> baseByItem = inventoryStockCountRepository.findLatestBasesByStoreId(storeId, asOf).stream()
                .collect(Collectors.toMap(InventoryStockCount::getItemId, Function.identity()));
        Map<Long, BigDecimal> changeByItem = inventoryTransactionRepository.sumChangeSinceLatestBaseByStoreId(storeId, asOf).stream()
                .collect(Collectors.toMap(ItemQtySum::getItemId, ItemQtySum::getQty));
        Map<Long, Instant> lastChangeByItem = inventoryTransactionRepository.findLastChangeByStoreId(storeId, asOf).stream()
                .collect(Collectors.toMap(ItemLastChange::getItemId, ItemLastChange::getLastAt));

        return items.stream()
                .map(item -> {
                    InventoryStockCount base = baseByItem.get(item.getId());
                    BigDecimal estimated = InventoryStockSummaryResponse.estimatedQty(base, changeByItem.getOrDefault(item.getId(), BigDecimal.ZERO));
                    return InventoryStockSummaryResponse.of(item, base, estimated,
                            incomingByItem.getOrDefault(item.getId(), BigDecimal.ZERO), lastChangeByItem.get(item.getId()),
                            InventoryPolicyCalculator.depletionDate(estimated, item.getPolicyBasis(), now));
                })
                .toList();
    }

    /**
     * 품목별 지금 추정 재고 (관리 단위, #157 AI 신메뉴 추천 맥락용). 재고 현황 목록의 estimatedQty 와 같은 계산이다.
     * - 기준점(초기 재고 · 실사)이 없는 품목 · 없거나 다른 매장 품목은 빠진다 (0으로 채우지 않는다)
     * - 장부가 실제보다 많이 빠졌으면 음수일 수 있다 (재고 현황의 CHECK_NEEDED). 사용 중지 품목도 기준점이 있으면 준다
     * - 품목 수와 관계없이 쿼리 하나. 한 문장이라 부르는 쪽 트랜잭션 격리 수준과 관계없이 한 시점의 수량이다 (동시에 실사가 저장돼도 섞이지 않는다)
     * 서버 안에서 부르는 계약이라 checkOwner 를 하지 않는다 (매장 권한은 부르는 쪽이 확인한다).
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> currentStocks(Long storeId, Collection<Long> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        return inventoryStockCountRepository.findEstimatedQtyByItemIds(storeId, Set.copyOf(itemIds), Instant.now()).stream()
                .collect(Collectors.toMap(ItemQtySum::getItemId, ItemQtySum::getQty));
    }

    /** 품목의 실사 기록 (초기 재고 포함). 기본 정렬은 기준 일시 최신순. 없거나 다른 매장 품목이면 404 */
    @Transactional(readOnly = true)
    public Page<InventoryStockCountResponse> getStockCounts(Long memberId, Long storeId, Long itemId, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        findItem(storeId, itemId);
        return inventoryStockCountRepository.findByItemId(itemId, withIdTieBreak(pageable)).map(InventoryStockCountResponse::from);
    }

    /** 품목의 장부 기록 (판매 · 취소 · 입고 · 폐기 · 손실). 기본 정렬은 발생 시각 최신순. 없거나 다른 매장 품목이면 404 */
    @Transactional(readOnly = true)
    public Page<InventoryTransactionResponse> getTransactions(Long memberId, Long storeId, Long itemId, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        findItem(storeId, itemId);
        return inventoryTransactionRepository.findByItemId(itemId, withIdTieBreak(pageable)).map(InventoryTransactionResponse::from);
    }

    /**
     * 정렬 끝에 id 최신순을 붙인다. 시각이 같은 기록(한 주문의 여러 줄 등)은 DB가 순서를 보장하지 않아서
     * 페이지를 넘길 때 같은 기록이 다시 나오거나 빠질 수 있다. 화면이 다른 정렬을 보내도 항상 붙인다.
     */
    private Pageable withIdTieBreak(Pageable pageable) {
        if (pageable.isUnpaged() || pageable.getSort().getOrderFor("id") != null) {
            return pageable;
        }
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                pageable.getSort().and(Sort.by(Sort.Direction.DESC, "id")));
    }

    private InventoryItem findItem(Long storeId, Long itemId) {
        return inventoryItemRepository.findByIdAndStoreId(itemId, storeId)
                .orElseThrow(() -> itemNotFound(itemId));
    }

    /** 기록 전에 품목을 잠그고 가져온다. 없거나 다른 매장 것이면 404, 사용 중지면 400 */
    private InventoryItem lockActiveItem(Long storeId, Long itemId, String action) {
        InventoryItem item = inventoryItemRepository.findByIdAndStoreIdForUpdate(itemId, storeId)
                .orElseThrow(() -> itemNotFound(itemId));
        if (!item.isActive()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "사용 중지된 품목에는 " + action + " 수 없습니다: " + itemId);
        }
        return item;
    }

    private Instant notFuture(OffsetDateTime at, String label) {
        Instant instant = at.toInstant();
        if (instant.isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, particle(label, "은", "는") + " 미래일 수 없습니다");
        }
        return instant;
    }

    /**
     * 초기 재고가 있어야 하고, at 이 가장 최근 기준점보다 뒤여야 한다.
     * 기준 시각 이전 · 같은 시각의 변동은 계산에 들어가지 않으므로 (기준 수량에 포함된 것으로 본다) 받지 않는다.
     * sameTimeIsConflict: 실사는 같은 시각이면 중복 기록이라 409, 폐기 · 손실은 400
     */
    private InventoryStockCount requireAfterLatestBase(Long itemId, Instant at, String label, boolean sameTimeIsConflict) {
        InventoryStockCount latest = inventoryStockCountRepository.findFirstByItemIdOrderByCountedAtDesc(itemId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "초기 재고를 먼저 입력하세요: " + itemId));
        if (sameTimeIsConflict && at.equals(latest.getCountedAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, particle(label, "이", "가") + " 가장 최근 기준점과 같습니다: " + latest.getCountedAt());
        }
        if (!at.isAfter(latest.getCountedAt())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    particle(label, "은", "는") + " 가장 최근 기준점(" + latest.getCountType() + " " + latest.getCountedAt() + ") 이후여야 합니다");
        }
        return latest;
    }

    /** 받침 유무에 맞는 조사를 붙인다 (발생 시각은 · 실사 일시는) */
    private static String particle(String word, String withFinal, String withoutFinal) {
        char last = word.charAt(word.length() - 1);
        boolean hasFinal = last >= '가' && last <= '힣' && (last - '가') % 28 != 0;
        return word + (hasFinal ? withFinal : withoutFinal);
    }

    private BigDecimal changeBetween(Long itemId, Instant after, Instant upTo) {
        BigDecimal sum = inventoryTransactionRepository.sumQtyDeltaBetween(itemId, after, upTo);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    private ResponseStatusException itemNotFound(Long itemId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "품목을 찾을 수 없습니다: " + itemId);
    }
}
