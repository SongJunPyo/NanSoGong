package com.nansogong.dto;

/** @param recorded 새로 기록했으면 true, 같은 주문이 이미 기록돼 있으면 false (둘 다 성공) */
public record PosPluginCouponUseResponse(boolean recorded) {}
