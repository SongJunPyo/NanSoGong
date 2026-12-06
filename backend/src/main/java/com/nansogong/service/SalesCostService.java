package com.nansogong.service;

import com.nansogong.dto.ExpenseConfirmationResponse;
import com.nansogong.dto.ExpensePeriodResponse;
import com.nansogong.dto.InventorySaleCost;
import com.nansogong.dto.InventorySaleCostQuery;
import com.nansogong.dto.SalesCostResponse;
import com.nansogong.dto.SalesMenuSales;
import com.nansogong.dto.SalesPeriodItem;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.SalesCostMissingReason;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.service.SalesCostCalculator.ExpenseLine;
import com.nansogong.service.SalesCostCalculator.Fraction;
import com.nansogong.service.SalesCostCalculator.MaterialCost;
import com.nansogong.service.SalesCostCalculator.SaleItemCost;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 원가율 · 비용 구성 조회 (구현-5-4, UF-18 3단계, #140). 기준은 docs/rules/domain.md 원가율 · 비용 구성.
 * - 매출액: 매출 집계 기준 (SalesSummaryService.sumByPosMenu)
 * - 재료 원가: 판매 항목별 장부 원가 (InventoryCostService.saleCosts, 재고 쪽 계약). 원래 판매의 영업일로 모은다
 * - 운영 비용: 비용 원본 (ExpenseService.getPeriod) 을 기간 배분
 * 계산은 SalesCostCalculator 에 있고, 여기서는 모으고 무엇을 나눌지만 정한다.
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다 (매출 조회와 같음).
 */
@Service
@RequiredArgsConstructor
public class SalesCostService {

    /** 한 번에 조회할 수 있는 최대 일수 (매출 · 입출금 · 비용 조회와 같음) */
    static final int MAX_DAYS = 366;

    /** 응답에 늘 붙이는 추정 가정 (#119 기준안 2) */
    static final List<String> ASSUMPTIONS = List.of(
            "재료 · 포장재 원가는 판매 수량 × 레시피 사용량 × 판매 시점 단가로 추정한 값입니다. 포장 · 배달 주문의 컵 · 뚜껑 등 포장재도 들어갑니다",
            "폐기 · 손실 · 실사 차이는 재료 · 포장재 원가에 넣지 않았습니다",
            "운영 비용은 입력된 비용 기준이며, 월세 · 월급처럼 기간이 있는 비용은 날짜 수로 나눠 반영했습니다");

    private final StoreService storeService;
    private final SalesSummaryService salesSummaryService;    // 매출액 · 받은 범위 (같은 매출 도메인)
    private final ExpenseService expenseService;              // 운영 비용 원본 · 월별 확인 (같은 매출 · 비용 도메인)
    private final InventoryCostService inventoryCostService;  // 재고 쪽 계약 (장부는 직접 읽지 않는다)
    private final SalesOrderItemRepository salesOrderItemRepository;

    /**
     * 기간의 원가율 · 총비용 · 항목별 금액과 비중.
     * 한 스냅샷에서 읽으려고 REPEATABLE_READ 로 묶는다 (비용 조회 ExpenseService.getPeriod 와 같은 방식).
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesCostResponse getCosts(Long memberId, Long storeId, LocalDate from, LocalDate to) {
        storeService.checkOwner(memberId, storeId);
        checkRange(from, to);
        Instant asOf = Instant.now();

        // 매출액 (반올림 전). 받은 날이 하루도 없으면 모른다
        SalesMenuSales sales = salesSummaryService.sumByPosMenu(storeId, from, to);
        BigDecimal salesExact = sales.receivedDays() == 0 ? null
                : sales.menus().stream().map(SalesMenuSales.Line::salesAmount).reduce(BigDecimal.ZERO, BigDecimal::add);

        // 재료 원가: 판매 자료를 모두 받았고 대상 판매의 원가가 모두 확인됐을 때만 확정한다 (#119 기준안 2)
        MaterialCost material = SalesCostCalculator.materialCost(itemCosts(storeId, from, to));
        boolean materialComplete = sales.fullyReceived() && material.complete();
        BigDecimal materialExact = materialComplete ? material.confirmedCost() : null;

        // 운영 비용: 입력된 비용 기준 (미확인 달 · 분류는 따로 알려 준다, 기준안 4)
        ExpensePeriodResponse expenses = expenseService.getPeriod(memberId, storeId, from, to);
        List<ExpenseLine> lines = expenses.expenses().stream()
                .map(e -> new ExpenseLine(e.category(), e.amount(), e.periodStart(), e.periodEnd(), e.allocation()))
                .toList();
        Map<ExpenseCategory, Fraction> byCategory = SalesCostCalculator.sumByCategory(lines, from, to);
        Fraction operating = SalesCostCalculator.total(byCategory.values());
        Fraction total = materialExact == null ? null : operating.plus(Fraction.of(materialExact));

        Set<ExpenseCategory> unconfirmedCategories = EnumSet.noneOf(ExpenseCategory.class);
        expenses.unconfirmed().forEach(c -> unconfirmedCategories.add(c.category()));
        List<SalesCostResponse.Category> categories = new ArrayList<>();
        byCategory.forEach((category, amount) -> categories.add(new SalesCostResponse.Category(
                category, amount.won(), SalesCostCalculator.percent(amount, total), !unconfirmedCategories.contains(category))));

        SalesCostResponse.Material materialResponse = new SalesCostResponse.Material(
                materialExact == null ? null : SalesCostCalculator.won(materialExact),
                SalesCostCalculator.won(material.confirmedCost()),
                materialExact == null ? null : SalesCostCalculator.percent(Fraction.of(materialExact), total),
                material.coverageRate(), material.confirmedQuantity(), material.targetQuantity(), material.missingItems());

        List<ExpenseConfirmationResponse> unconfirmed = expenses.unconfirmed();
        return new SalesCostResponse(from, to, asOf,
                salesExact == null ? null : SalesCostCalculator.won(salesExact),
                sales.fullyReceived(), sales.receivedFrom(), sales.syncedUntil(),
                SalesCostCalculator.percent(materialExact, salesExact),
                materialResponse,
                operating.won(),
                total == null ? null : total.won(),
                categories, unconfirmed, ASSUMPTIONS);
    }

    /**
     * 기간 판매 항목마다 원가 상태를 정한다. 차감이 끝난(DONE) 남은 수량이 있는 항목만 재고 쪽에 묻는다.
     * PENDING · NEEDS_FIX 는 원가 미확인, SKIPPED 는 반영률 대상에서 뺀다. 재고 결과에 없는 DONE 항목은 0원이 아니라 미확인(장부 없음).
     */
    private List<SaleItemCost> itemCosts(Long storeId, LocalDate from, LocalDate to) {
        List<SalesPeriodItem> items = salesOrderItemRepository.findPeriodItems(storeId, from, to);
        List<InventorySaleCostQuery> queries = items.stream()
                .filter(i -> i.deductStatus() == SalesDeductStatus.DONE && i.netQuantity() > 0)
                .map(i -> new InventorySaleCostQuery(i.salesOrderItemId(), i.quantity(), i.canceledQuantity()))
                .toList();
        Map<Long, InventorySaleCost> costs = queries.isEmpty() ? Map.of() : inventoryCostService.saleCosts(storeId, queries);
        return items.stream().map(i -> itemCost(i, costs.get(i.salesOrderItemId()))).toList();
    }

    private static SaleItemCost itemCost(SalesPeriodItem item, InventorySaleCost cost) {
        int net = item.netQuantity();
        return switch (item.deductStatus()) {
            case PENDING -> SaleItemCost.missing(net, SalesCostMissingReason.NOT_DEDUCTED);
            case NEEDS_FIX -> SaleItemCost.missing(net, SalesCostMissingReason.NEEDS_FIX);
            case SKIPPED -> SaleItemCost.skipped(net);
            case DONE -> {
                if (cost == null) {
                    yield SaleItemCost.missing(net, SalesCostMissingReason.NO_LEDGER);
                }
                yield switch (cost.status()) {
                    case CONFIRMED -> SaleItemCost.confirmed(net, cost.cost());
                    case NO_UNIT_COST -> SaleItemCost.missing(net, SalesCostMissingReason.NO_UNIT_COST);
                    case CANCEL_PENDING -> SaleItemCost.missing(net, SalesCostMissingReason.CANCEL_PENDING);
                };
            }
        };
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 시작일이 종료일보다 늦습니다");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 기간은 " + MAX_DAYS + "일까지입니다");
        }
    }
}
