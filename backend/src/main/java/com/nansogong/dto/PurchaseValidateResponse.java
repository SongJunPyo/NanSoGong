package com.nansogong.dto;

import com.nansogong.model.PurchasePlanIssueCode;

import java.math.BigDecimal;
import java.util.List;

/**
 * 발주 계획 검증 결과 (#305). 예시: contracts/purchase-suggest/validate.*.response.json
 * 숫자는 모두 Spring 이 계산한다. 총액 = 줄 금액 합 + 배송비 합.
 *
 * @param calculated 계산할 수 없으면 null
 */
public record PurchaseValidateResponse(boolean valid, List<Issue> issues, Calculated calculated) {

    /** itemId 는 품목과 무관한 항목이면 null. message 는 사장님에게 그대로 보여 줄 수 있는 문장 */
    public record Issue(PurchasePlanIssueCode code, Long itemId, String message) {}

    public record Calculated(List<LineCalc> items, BigDecimal shippingFeeTotal, BigDecimal totalAmount) {}

    /** lineAmount = qty × unitPrice, pricePerUnit = 관리 단위 1당 가격 = unitPrice ÷ unitsPerOrder (소수 넷째 자리 반올림) */
    public record LineCalc(Long itemId, BigDecimal lineAmount, BigDecimal pricePerUnit) {}
}
