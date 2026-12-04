package com.nansogong.dto;

import java.util.List;

/** 장바구니에 지금 쓸 수 있는 쿠폰 (#393). 할인이 큰 순. 없으면 빈 목록 */
public record PosPluginCouponsResponse(List<PosPluginCouponResponse> coupons) {}
