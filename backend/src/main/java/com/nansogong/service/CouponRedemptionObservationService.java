package com.nansogong.service;

import com.nansogong.dto.CouponCollectionObservation;
import com.nansogong.repository.CouponRedemptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/** 쿠폰 도메인이 연동 도메인에 제공하는 장부 관측치. 수집 완료 여부는 판정하지 않는다. */
@Service
@RequiredArgsConstructor
public class CouponRedemptionObservationService {
    private final CouponRedemptionRepository redemptions;

    @Transactional(readOnly = true)
    public CouponCollectionObservation observe(Long storeId, Long integrationId, Instant from, Instant to, Instant asOf) {
        return redemptions.observeCollection(storeId, integrationId, from, to, asOf);
    }
}
