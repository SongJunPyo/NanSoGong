package com.nansogong.dto;

import com.nansogong.model.CouponGoal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * 쿠폰 운영 설정 저장 (PUT /api/stores/{storeId}/coupons/settings, UF-07 1단계)
 *
 * @param monthlyBudget   한 달 최대 할인 부담 (원, 0 이상)
 * @param excludedMenuIds 쿠폰에 넣지 않을 이 매장 기본 메뉴 (옵션 메뉴 · 다른 매장 메뉴는 400)
 * @param excludedHours   쿠폰을 쓰지 않을 시간대, 5개까지
 * @param readjustLimit   AI 가 검증 실패 뒤 조건을 고치는 최대 횟수 (1 ~ 2)
 */
public record CouponSettingsRequest(
        @NotNull CouponGoal goal,
        @NotNull @PositiveOrZero @Digits(integer = 17, fraction = 0) BigDecimal monthlyBudget,
        @NotNull @Size(max = 50) List<@NotNull Long> excludedMenuIds,
        @NotNull @Size(max = 5) List<@NotNull @Valid CouponTimeRange> excludedHours,
        @NotNull @Min(1) @Max(2) Integer readjustLimit
) {}
