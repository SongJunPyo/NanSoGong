package com.nansogong.service;

import com.nansogong.dto.OptionQty;
import com.nansogong.dto.ResolvedMenu;
import com.nansogong.dto.SalesDeductTarget;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrderItemOption;
import com.nansogong.repository.InventoryTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * 판매 재고 차감 · 취소 환원 (구현-3-5, docs/rules/domain.md 판매 → 재고 차감).
 * 서버 안에서만 부른다 (InventoryDeductJob). 판매 데이터는 SalesService 계약으로만 읽고 쓴다.
 *
 * 장부 모양: 판매 차감(SALE)은 항상 **판매 수량 전체**로 쓰고, 취소된 수량은 취소 환원(CANCEL) 행으로 쓴다.
 * 차감 전에 이미 취소된 수량도 차감할 때 바로 환원 행을 쓴다. 그래서 "어디까지 환원했나"를 장부만 보고 알 수 있다
 * (가장 큰 CANCEL:{id}:{누적취소수량} 키, 없으면 0).
 * 예) 라떼 3잔(우유 200ml), 1잔 취소 후 차감 → SALE −600, CANCEL:{id}:1 +200. 나중에 1잔 더 취소 → CANCEL:{id}:2 +200
 */
@Service
@RequiredArgsConstructor
public class InventoryDeductService {

    private final SalesService salesService;
    private final MenuService menuService;
    private final RecipeService recipeService;
    private final MenuCostService menuCostService;
    private final InventoryTransactionRepository inventoryTransactionRepository;

    /**
     * 판매 항목 1줄을 차감한다. 주문 행을 잠그므로 같은 주문의 취소 재수신 · 다른 차감과 차례로 처리된다.
     * - DONE 이면 아무것도 하지 않는다 (다시 불러도 한 번만 반영)
     * - 판매가 전부 취소됐으면 장부 없이 DONE
     * - 메뉴가 제외(EXCLUDED)면 SKIPPED, 메뉴 · 옵션 연결이 없거나 레시피가 없거나 사용량이 음수면 NEEDS_FIX (domain.md 17)
     * - 주문 시각이 지금보다 뒤면 아무것도 하지 않고 지금 상태(PENDING 등)를 그대로 돌려준다 (#345)
     *
     * @return 처리 후 차감 상태
     */
    @Transactional
    public SalesDeductStatus deductForSale(Long salesOrderItemId) {
        return deduct(salesOrderItemId).status();
    }

    /** 차감 한 번의 결과. waitUntil = 주문 시각이 아직 오지 않아 아무것도 하지 않았을 때 그 주문 시각 (상태 그대로, 그 뒤 회차에 다시) */
    public record DeductResult(SalesDeductStatus status, Instant waitUntil) {
        public boolean waiting() {
            return waitUntil != null;
        }
    }

    /**
     * {@link #deductForSale} 와 같지만, 주문 시각이 지금보다 뒤인 판매는 차감하지 않고 waitUntil 에 주문 시각을 담아 돌려준다 (#345).
     * 미래 시각 장부가 미리 생기면 날이 지날 때마다 그날 몫이 빠져 재고가 계속 줄어 보인다. 시각이 지난 뒤 다음 회차에 차감한다
     */
    @Transactional
    public DeductResult deduct(Long salesOrderItemId) {
        SalesDeductTarget target = salesService.getItemForDeduct(salesOrderItemId);
        if (target.deductStatus() == SalesDeductStatus.DONE) {
            return new DeductResult(SalesDeductStatus.DONE, null);
        }
        if (target.orderedAt().isAfter(Instant.now())) {
            return new DeductResult(target.deductStatus(), target.orderedAt());
        }
        return new DeductResult(deductNow(target), null);
    }

    private SalesDeductStatus deductNow(SalesDeductTarget target) {
        if (target.deductQuantity() == 0) {
            return mark(target, SalesDeductStatus.DONE, null);
        }

        List<String> optionCodes = target.options().stream().map(SalesOrderItemOption::code).toList();
        ResolvedMenu resolved = menuService.resolve(target.storeId(), target.integrationId(), target.posMenuCode(), optionCodes);
        if (resolved.status() == PosMappingStatus.EXCLUDED) {
            return mark(target, SalesDeductStatus.SKIPPED, null);
        }
        if (!resolved.complete()) {
            return mark(target, SalesDeductStatus.NEEDS_FIX, "메뉴 · 옵션 연결 없음: " + unmappedCodes(resolved));
        }

        Map<Long, BigDecimal> usage = recipeService.usageOf(resolved.menuId(), optionQtys(target, resolved), target.orderType(), target.orderedAt());
        if (usage.isEmpty()) {
            return mark(target, SalesDeductStatus.NEEDS_FIX, "레시피 없음: 메뉴 " + resolved.menuId());
        }
        List<Long> negative = usage.entrySet().stream()
                .filter(e -> e.getValue().signum() < 0).map(Map.Entry::getKey).sorted().toList();
        if (!negative.isEmpty()) {
            return mark(target, SalesDeductStatus.NEEDS_FIX, "사용량이 음수인 품목: " + negative);
        }

        BigDecimal quantity = BigDecimal.valueOf(target.quantity());
        // 판매 시각의 단가 사본. 단가 기록이 없는 품목은 비워 두고 차감은 그대로 한다 (취소 환원은 이 단가를 복사한다)
        Map<Long, BigDecimal> unitCosts = menuCostService.unitCostsAt(target.storeId(), usage.keySet(), target.orderedAt());
        List<InventoryTransaction> sales = usage.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> InventoryTransaction.sale(target.storeId(), e.getKey(), target.salesOrderItemId(),
                        e.getValue().multiply(quantity).negate(), unitCosts.get(e.getKey()), target.orderedAt()))
                .toList();
        sales = inventoryTransactionRepository.saveAll(sales);
        reverse(target, sales, List.of(), 0);
        return mark(target, SalesDeductStatus.DONE, null);
    }

    /**
     * 차감이 끝난(DONE) 판매 항목의 늘어난 취소 수량만큼 환원 행을 추가한다. 주문 행을 잠그고 처리한다.
     * DONE 이 아니면 하지 않는다 (아직 차감 전이면 차감할 때 함께 환원한다).
     *
     * @return 환원 행을 새로 썼으면 true
     */
    @Transactional
    public boolean applyCancel(Long salesOrderItemId) {
        SalesDeductTarget target = salesService.getItemForDeduct(salesOrderItemId);
        if (target.deductStatus() != SalesDeductStatus.DONE) {
            return false;
        }
        List<InventoryTransaction> sales = inventoryTransactionRepository
                .findBySalesOrderItemIdAndTxnTypeOrderById(salesOrderItemId, InventoryTransactionType.SALE);
        if (sales.isEmpty()) {
            return false;   // 전부 취소된 뒤 차감했거나 재고를 쓰지 않은 판매
        }
        List<InventoryTransaction> cancels = inventoryTransactionRepository
                .findBySalesOrderItemIdAndTxnTypeOrderById(salesOrderItemId, InventoryTransactionType.CANCEL);
        int applied = cancels.stream().mapToInt(InventoryTransaction::cumulativeCanceled).max().orElse(0);
        return reverse(target, sales, cancels, applied);
    }

    /**
     * 누적 취소 수량이 applied 보다 늘었으면 판매 차감 행마다 환원 행을 쓴다.
     * 환원량 = 차감량 × (지금 누적 취소 − applied) / 판매 수량. 전부 취소되면 남은 양을 그대로 되돌려 합이 정확히 0 이 되게 한다.
     */
    private boolean reverse(SalesDeductTarget target, List<InventoryTransaction> sales,
                            List<InventoryTransaction> cancels, int applied) {
        int canceled = target.canceledQuantity();
        if (canceled <= applied) {
            return false;
        }
        Map<Long, BigDecimal> reversedBySale = new HashMap<>();
        cancels.forEach(c -> reversedBySale.merge(c.getReversedInventoryTransactionId(), c.getQtyDelta(), BigDecimal::add));

        Instant occurredAt = cancelOccurredAt(target);
        List<InventoryTransaction> rows = new ArrayList<>();
        for (InventoryTransaction sale : sales) {
            BigDecimal remaining = sale.getQtyDelta().negate()
                    .subtract(reversedBySale.getOrDefault(sale.getId(), BigDecimal.ZERO));
            BigDecimal qty = canceled == target.quantity()
                    ? remaining
                    : sale.getQtyDelta().negate().multiply(BigDecimal.valueOf(canceled - applied))
                            .divide(BigDecimal.valueOf(target.quantity()), 3, RoundingMode.HALF_UP);
            if (qty.signum() > 0) {
                rows.add(InventoryTransaction.cancel(sale, qty, occurredAt, canceled));
            }
        }
        inventoryTransactionRepository.saveAll(rows);
        return !rows.isEmpty();
    }

    /** 취소 환원의 발생 시각: 주문의 취소 시각. 없거나 판매 시각보다 이르면 (POS 값 이상) 지금 */
    private Instant cancelOccurredAt(SalesDeductTarget target) {
        Instant canceledAt = target.canceledAt();
        return canceledAt != null && !canceledAt.isBefore(target.orderedAt()) && !canceledAt.isAfter(Instant.now())
                ? canceledAt
                : Instant.now();
    }

    /** 옵션별 usageOf 입력. resolve 결과는 넘긴 옵션 코드와 같은 순서다. 제외된 옵션은 menuId null (사용량 0) */
    private List<OptionQty> optionQtys(SalesDeductTarget target, ResolvedMenu resolved) {
        return IntStream.range(0, target.options().size())
                .mapToObj(i -> {
                    ResolvedMenu.ResolvedOption option = resolved.options().get(i);
                    Long menuId = option.status() == PosMappingStatus.MAPPED ? option.menuId() : null;
                    return new OptionQty(menuId, target.options().get(i).qty());
                })
                .toList();
    }

    private String unmappedCodes(ResolvedMenu resolved) {
        List<String> codes = new ArrayList<>();
        if (resolved.status() == PosMappingStatus.UNMAPPED) {
            codes.add(resolved.posMenuCode());
        }
        resolved.options().stream()
                .filter(o -> o.status() == PosMappingStatus.UNMAPPED)
                .map(o -> resolved.posMenuCode() + "+" + o.posOptionCode())
                .collect(Collectors.toCollection(() -> codes));
        return String.join(", ", codes);
    }

    private SalesDeductStatus mark(SalesDeductTarget target, SalesDeductStatus status, String error) {
        salesService.markDeductStatus(target.salesOrderItemId(), status, error);
        return status;
    }
}
