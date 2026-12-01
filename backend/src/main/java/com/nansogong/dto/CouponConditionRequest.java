package com.nansogong.dto;

import com.nansogong.model.CouponDayOfWeek;
import com.nansogong.model.CouponDiscountType;
import com.nansogong.model.CouponGoal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * AI 가 만든 쿠폰 조건 후보 (POST /internal/ai-jobs/{jobId}/coupon-conditions/validate, #150). 예시: contracts/coupon-suggest/validate.request.json
 * 형식이 틀리면 400 (메뉴 중복 · 할인율 범위 · 원 미만 할인액 · 기간 역순 · 시간 역순 · 요일 중복). 내용 문제는 검증 결과의 issues 로 준다.
 * 같은 모양이 제안 payload 로 저장된다.
 */
public record CouponConditionRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull CouponGoal goal,
        @NotEmpty @Size(max = 50) List<@NotNull @Positive Long> menuIds,
        @NotNull CouponDiscountType discountType,
        @NotNull @Positive BigDecimal discountValue,
        @NotNull LocalDate validFrom,
        @NotNull LocalDate validTo,
        @NotNull @Size(max = 5) List<@NotNull @Valid CouponTimeRange> timeRanges,
        @NotNull @Size(max = 7) List<@NotNull CouponDayOfWeek> daysOfWeek,
        @NotNull @Min(1) Integer issueQty,
        @Min(1) Integer usageLimitQty,
        @NotBlank @Size(max = 500) String reason
) {}
