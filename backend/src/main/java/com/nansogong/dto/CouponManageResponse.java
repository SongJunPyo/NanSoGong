package com.nansogong.dto;

import java.util.List;
import java.util.Map;

public record CouponManageResponse(CouponResponse coupon, Map<String, Object> conditions,
                                   List<CouponResponse> history) {}
