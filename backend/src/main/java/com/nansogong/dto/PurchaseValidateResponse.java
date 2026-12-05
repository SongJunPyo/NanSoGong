package com.nansogong.dto;

import com.nansogong.model.PurchasePlanIssueCode;

import java.math.BigDecimal;
import java.util.List;

/**
 * 발주 계획 검증 결과 (#305 · #463). 예시: contracts/purchase-suggest/validate.*.response.json
 * 숫자는 모두 Spring 이 계산한다.
 *
 * @param valid      issues 가 비었고 통과한 후보가 하나 이상
 * @param issues     계획 전체의 문제. 하나라도 있으면 저장할 수 없다
 * @param candidates 요청 후보와 같은 순서
 */
public record PurchaseValidateResponse(boolean valid, List<Issue> issues, List<CandidateResult> candidates) {

    /** message 는 사장님에게 그대로 보여 줄 수 있는 문장 */
    public record Issue(PurchasePlanIssueCode code, String message) {}

    /** @param calculated 계산할 수 없으면 null */
    public record CandidateResult(boolean valid, List<Issue> issues, Calculated calculated) {}

    /**
     * lineAmount = qty × unitPrice, pricePerUnit = 관리 단위 1당 가격 = unitPrice ÷ unitsPerOrder (소수 넷째 자리 반올림),
     * totalAmount = lineAmount + shippingFee
     */
    public record Calculated(BigDecimal lineAmount, BigDecimal pricePerUnit, BigDecimal totalAmount) {}
}
