package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 발주 제안 payload (#305 · #463, 품목 하나) = 검증을 통과한 후보 + Spring 이 계산한 금액 · 붙인 후보 번호.
 * 예시: contracts/purchase-suggest/suggestion.request.json 의 payload. 후보는 totalAmount 오름차순이고 첫 후보가 추천이다.
 * 승인(#400)은 사장님이 고른 후보(candidateId) 하나만 승인 범위에 넣는다.
 */
public record PurchaseSuggestionPayload(@NotNull @Positive Long itemId,
                                        @NotNull @Valid PurchasePlanRequest.Designated designated,
                                        @NotEmpty @Size(max = 10) List<@NotNull @Valid Candidate> candidates) {

    /**
     * 후보 칸은 계획({@link PurchasePlanRequest.Candidate})과 같고 아래가 더 있다.
     *
     * @param candidateId Spring 이 저장할 때 붙이는 후보 번호 (C1, C2 …). Python 은 보내지 않는다 (null). 승인 요청이 이 값으로 후보를 고른다
     * @param optionName  옵션의 화면 이름. Spring 이 저장할 때 조회 기록에서 채운다 (Python 은 보내지 않는다). 주문서 명령 optionName 의 재료 (#408)
     * @param lineAmount  qty × unitPrice
     * @param totalAmount lineAmount + shippingFee
     */
    public record Candidate(@Size(min = 1, max = 20) String candidateId,
                            @Positive Long supplierId,
                            @Size(min = 1, max = 50) String mallKey,
                            @NotBlank @Size(max = 255) String productRef,
                            @NotBlank @Size(max = 100) String productName,
                            @Size(min = 1, max = 100) String optionId,
                            @Size(min = 1, max = 100) String optionName,
                            @NotBlank @Size(max = 100) String sellerName,
                            @NotNull @Positive Integer qty,
                            @NotNull @Positive BigDecimal unitsPerOrder,
                            @NotNull @PositiveOrZero BigDecimal unitPrice,
                            @NotNull @PositiveOrZero BigDecimal shippingFee,
                            @NotNull LocalDate expectedArrival,
                            @NotNull OffsetDateTime checkedAt,
                            @Valid PurchasePlanRequest.Alternative alternative,
                            @NotNull @PositiveOrZero BigDecimal lineAmount,
                            @NotNull @PositiveOrZero BigDecimal totalAmount) {

        public PurchasePlanRequest.Candidate toPlanCandidate() {
            return new PurchasePlanRequest.Candidate(supplierId, mallKey, productRef, productName, optionId, sellerName, qty,
                    unitsPerOrder, unitPrice, shippingFee, expectedArrival, checkedAt, alternative);
        }

        /** 수량 · 금액만 바꾼 사본 (사장님 수정, 후보 번호 · 상품은 그대로) */
        public Candidate withQty(int newQty) {
            BigDecimal line = unitPrice.multiply(BigDecimal.valueOf(newQty));
            return new Candidate(candidateId, supplierId, mallKey, productRef, productName, optionId, optionName, sellerName, newQty, unitsPerOrder,
                    unitPrice, shippingFee, expectedArrival, checkedAt, alternative, line, line.add(shippingFee));
        }
    }

    public PurchasePlanRequest toPlan() {
        return new PurchasePlanRequest(itemId, designated, candidates.stream().map(Candidate::toPlanCandidate).toList());
    }
}
