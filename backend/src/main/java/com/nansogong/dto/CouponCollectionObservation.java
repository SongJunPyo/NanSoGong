package com.nansogong.dto;

import java.time.Instant;

/** 기간 안에 발생해 기준 시각까지 받은 쿠폰 장부 이벤트만 센다. */
public record CouponCollectionObservation(long pluginUses, long otherEvents, Instant lastReceivedAt) {}
