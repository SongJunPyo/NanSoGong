package com.nansogong.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.nansogong.model.PurchaseAlternativeReason;
import com.nansogong.model.PurchaseDesignatedOutcome;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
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
 * <p>
 * 단골 가게 줄(#423): 상품 코드(productRef)가 없는 후보다. 온라인으로 확인하지 않아 상품 코드 · 판매자 · 옵션 · 확인 시각 · 배송비 · 대안이 없고,
 * 산 적이 없으면 단가 · 줄 금액 · 총액도 없다 (0원으로 채우지 않는다). designated.outcome = MANUAL_SUPPLIER 인 제안에만 있다.
 * 그 밖의 후보(온라인)는 모든 칸이 있어야 한다.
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
                            @Size(max = 255) String productRef,
                            @NotBlank @Size(max = 100) String productName,
                            @Size(min = 1, max = 100) String optionId,
                            @Size(min = 1, max = 100) String optionName,
                            @Size(max = 100) String sellerName,
                            @NotNull @Positive Integer qty,
                            @NotNull @Positive BigDecimal unitsPerOrder,
                            @PositiveOrZero BigDecimal unitPrice,
                            @PositiveOrZero BigDecimal shippingFee,
                            LocalDate expectedArrival,
                            OffsetDateTime checkedAt,
                            @Valid PurchasePlanRequest.Alternative alternative,
                            @PositiveOrZero BigDecimal lineAmount,
                            @PositiveOrZero BigDecimal totalAmount) {

        /** 사장님이 "대안 추천 받기"로 요청해 찾은 대안인지 (#615) */
        @JsonIgnore
        public boolean isOwnerRequested() {
            return alternative != null && alternative.reason() == PurchaseAlternativeReason.OWNER_REQUESTED;
        }

        /** 단골 가게 줄인지 (상품 코드 없음, #423) */
        @JsonIgnore
        public boolean isManualLine() {
            return productRef == null;
        }

        /**
         * 후보 모양: 온라인 후보는 상품 코드 · 판매자 · 단가 · 배송비 · 도착일 · 확인 시각 · 금액이 모두 있어야 한다.
         * 단골 가게 줄은 쇼핑몰 · 옵션 · 판매자 · 확인 시각 · 배송비 · 대안이 없고, 단가 · 줄 금액 · 총액은 셋 다 있거나 셋 다 없다
         */
        @JsonIgnore
        @AssertTrue(message = "후보 칸이 온라인 후보 · 단골 가게 줄 모양에 맞지 않습니다")
        public boolean isShapeValid() {
            if (!isManualLine()) {
                return !productRef.isBlank() && sellerName != null && !sellerName.isBlank() && unitPrice != null && shippingFee != null
                        && expectedArrival != null && checkedAt != null && lineAmount != null && totalAmount != null;
            }
            boolean priced = unitPrice != null;
            return supplierId != null && mallKey == null && optionId == null && optionName == null && sellerName == null
                    && checkedAt == null && shippingFee == null && alternative == null
                    && (lineAmount != null) == priced && (totalAmount != null) == priced;
        }

        public PurchasePlanRequest.Candidate toPlanCandidate() {
            return new PurchasePlanRequest.Candidate(supplierId, mallKey, productRef, productName, optionId, sellerName, qty,
                    unitsPerOrder, unitPrice, shippingFee, expectedArrival, checkedAt, alternative);
        }

        /** 후보 번호만 바꾼 사본 (대안 탐색 새 버전에 단골 가게 줄을 붙일 때, #423) */
        public Candidate withCandidateId(String newId) {
            return new Candidate(newId, supplierId, mallKey, productRef, productName, optionId, optionName, sellerName, qty, unitsPerOrder,
                    unitPrice, shippingFee, expectedArrival, checkedAt, alternative, lineAmount, totalAmount);
        }

        /** 수량 · 금액만 바꾼 사본 (사장님 수정, 후보 번호 · 상품은 그대로). 단가를 모르는 단골 가게 줄은 금액도 없다 */
        public Candidate withQty(int newQty) {
            BigDecimal line = unitPrice == null ? null : unitPrice.multiply(BigDecimal.valueOf(newQty));
            BigDecimal total = line == null ? null : line.add(shippingFee == null ? BigDecimal.ZERO : shippingFee);
            return new Candidate(candidateId, supplierId, mallKey, productRef, productName, optionId, optionName, sellerName, newQty, unitsPerOrder,
                    unitPrice, shippingFee, expectedArrival, checkedAt, alternative, line, total);
        }
    }

    /** 단골 가게 줄은 단골 가게 제안(designated.outcome = MANUAL_SUPPLIER)에만, 그 제안의 거래처로만 있다 */
    @JsonIgnore
    @AssertTrue(message = "단골 가게 줄은 단골 가게 제안에만 있습니다")
    public boolean isManualLinesAllowed() {
        if (candidates == null || designated == null) {
            return true;
        }
        return candidates.stream().filter(c -> c != null && c.isManualLine()).allMatch(c ->
                designated.outcome() == PurchaseDesignatedOutcome.MANUAL_SUPPLIER && designated.supplierId() != null
                        && designated.supplierId().equals(c.supplierId()));
    }

    /** 대안 후보가 있는 제안인지 (자동 대안 · 대안 추천 받기 결과). 대안 추천은 주 거래처 줄만 있는 제안에서만 받는다 (#615) */
    @JsonIgnore
    public boolean hasAlternative() {
        return candidates.stream().anyMatch(c -> c.alternative() != null);
    }

    /** 단골 가게 줄이 있는 제안인지 (#423) */
    @JsonIgnore
    public boolean hasManualLine() {
        return candidates.stream().anyMatch(Candidate::isManualLine);
    }

    public PurchasePlanRequest toPlan() {
        return new PurchasePlanRequest(itemId, designated, candidates.stream().map(Candidate::toPlanCandidate).toList());
    }
}
