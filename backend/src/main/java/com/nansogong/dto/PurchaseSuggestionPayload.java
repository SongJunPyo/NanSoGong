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
 * 발주 제안 payload (#305) = 검증을 통과한 계획 + Spring 이 계산한 줄 금액 · 총액.
 * 예시: contracts/purchase-suggest/suggestion.request.json 의 payload. 승인 범위(P4)가 이 값을 쓴다.
 * 줄 칸은 계획({@link PurchasePlanRequest.Line})과 같고 lineAmount(= qty × unitPrice)만 더 있다.
 */
public record PurchaseSuggestionPayload(@NotNull @Positive Long supplierId,
                                        @NotEmpty @Size(max = 100) List<@NotNull @Valid Line> items,
                                        @NotNull @PositiveOrZero BigDecimal totalAmount) {

    public record Line(@NotNull @Positive Long itemId,
                       @NotBlank @Size(max = 255) String productRef,
                       @NotBlank @Size(max = 100) String productName,
                       @Size(min = 1, max = 100) String optionId,
                       @NotBlank @Size(max = 100) String sellerName,
                       @NotNull @Positive Integer qty,
                       @NotNull @Positive BigDecimal unitsPerOrder,
                       @NotNull @PositiveOrZero BigDecimal unitPrice,
                       @NotNull @PositiveOrZero BigDecimal shippingFee,
                       @NotNull LocalDate expectedArrival,
                       @NotNull OffsetDateTime checkedAt,
                       @Valid PurchasePlanRequest.Alternative alternative,
                       @NotNull @PositiveOrZero BigDecimal lineAmount) {

        PurchasePlanRequest.Line toPlanLine() {
            return new PurchasePlanRequest.Line(itemId, productRef, productName, optionId, sellerName, qty, unitsPerOrder,
                    unitPrice, shippingFee, expectedArrival, checkedAt, alternative);
        }
    }

    public PurchasePlanRequest toPlan() {
        return new PurchasePlanRequest(supplierId, items.stream().map(Line::toPlanLine).toList());
    }
}
