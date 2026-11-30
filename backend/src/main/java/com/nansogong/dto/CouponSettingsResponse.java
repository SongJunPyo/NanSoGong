package com.nansogong.dto;

import com.nansogong.model.CouponGoal;

import java.math.BigDecimal;
import java.util.List;

/**
 * 쿠폰 운영 설정 조회
 *
 * @param configured 사장님이 한 번이라도 저장했는지. false 면 나머지는 기본값 (목표 · 예산 없음, 재조정 한도 2)
 * @param goal       저장된 목표가 지금 코드에 없는 값이면 null (다시 골라야 한다)
 */
public record CouponSettingsResponse(
        boolean configured,
        CouponGoal goal,
        BigDecimal monthlyBudget,
        List<Long> excludedMenuIds,
        List<CouponTimeRange> excludedHours,
        int readjustLimit
) {}
