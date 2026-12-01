package com.nansogong.service;

import com.nansogong.dto.SalesCostResponse;
import com.nansogong.dto.SalesProfitResponse;
import com.nansogong.model.SalesProfitMissing;
import com.nansogong.model.SalesProfitStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 예상 이익 조회 (구현-5-5, UF-18 4 · 5단계, #174). 기준은 docs/rules/domain.md 예상 이익.
 * 매출액 · 재료 원가 · 운영 비용은 원가율 · 비용 구성(SalesCostService.getCosts)을 그대로 쓴다.
 * getCosts 가 매장 권한 · 기간 검사와 한 스냅샷(REPEATABLE_READ) 조회를 맡으므로 여기서 다시 계산하거나 읽지 않는다.
 */
@Service
@RequiredArgsConstructor
public class SalesProfitService {

    /** 적용 기준 (UF-18 "반영된 항목 · 추정 가정과 적용 기준") */
    static final List<String> BASIS = List.of(
            "매출 · 재료 원가는 POS 판매 영업일 기준이며, 나중에 들어온 취소도 원래 판매일에서 뺍니다",
            "운영 비용은 비용 적용 기간에 날짜 수로 나눠 반영하며, 통장의 실제 출금일과 다를 수 있습니다",
            "재료 구매 대금은 운영 비용에 넣지 않고, 판매에 쓴 만큼만 재료 원가로 반영합니다",
            "예상 이익은 원 단위로 반올림한 매출액 · 재료 원가 · 운영 비용끼리 뺀 값입니다");

    /** 원가율 · 비용 구성의 추정 가정 뒤에 붙인다 */
    static final String PROFIT_ASSUMPTION = "예상 이익은 매출에서 추정 원가와 운영 비용을 뺀 추정값이며, 통장 입출금(순입출금)과 다릅니다";

    private final SalesCostService salesCostService;

    public SalesProfitResponse getProfit(Long memberId, Long storeId, LocalDate from, LocalDate to) {
        return toProfit(salesCostService.getCosts(memberId, storeId, from, to));
    }

    /**
     * 원가율 · 비용 구성 결과 → 예상 이익.
     * 판매 자료를 다 받지 못했거나 원가 미확인 판매가 있으면 (재료 원가 null) 예상 이익은 null.
     * 운영 비용 미확인은 금액을 막지 않고 상태 · 미확인 목록으로 알린다 (입력된 비용 기준).
     */
    static SalesProfitResponse toProfit(SalesCostResponse cost) {
        SalesCostResponse.Material m = cost.material();

        List<SalesProfitMissing> missing = new ArrayList<>();
        if (!cost.salesFullyReceived()) {
            missing.add(SalesProfitMissing.SALES_NOT_RECEIVED);
        }
        if (m.missingItems().values().stream().mapToLong(Long::longValue).sum() > 0) {
            missing.add(SalesProfitMissing.MATERIAL_COST_UNCONFIRMED);
        }
        if (!cost.unconfirmed().isEmpty()) {
            missing.add(SalesProfitMissing.EXPENSE_UNCONFIRMED);
        }

        BigDecimal profit = cost.salesAmount() == null || m.amount() == null ? null
                : cost.salesAmount().subtract(m.amount()).subtract(cost.operatingCost());
        SalesProfitStatus status = profit == null ? SalesProfitStatus.UNAVAILABLE
                : missing.contains(SalesProfitMissing.EXPENSE_UNCONFIRMED) ? SalesProfitStatus.EXPENSES_UNCONFIRMED
                : SalesProfitStatus.CONFIRMED;

        return new SalesProfitResponse(cost.from(), cost.to(), cost.asOf(), profit, status, List.copyOf(missing),
                cost.salesAmount(), cost.salesFullyReceived(), cost.receivedFrom(), cost.syncedUntil(),
                new SalesProfitResponse.Material(m.amount(), m.confirmedAmount(), m.coverageRate(),
                        m.confirmedQuantity(), m.targetQuantity(), m.missingItems()),
                cost.operatingCost(),
                cost.categories().stream()
                        .map(c -> new SalesProfitResponse.Category(c.category(), c.amount(), c.confirmed()))
                        .toList(),
                cost.unconfirmed(),
                BASIS,
                Stream.concat(cost.assumptions().stream(), Stream.of(PROFIT_ASSUMPTION)).toList());
    }
}
