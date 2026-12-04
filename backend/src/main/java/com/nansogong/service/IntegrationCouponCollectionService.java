package com.nansogong.service;

import com.nansogong.dto.CouponCollectionObservation;
import com.nansogong.dto.CouponCollectionStatus;
import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.exception.CouponCollectionException;
import com.nansogong.model.IntegrationStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** 토스 POS 쿠폰 사용 수집의 확인 가능한 상태만 제공한다 (#239). */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class IntegrationCouponCollectionService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private final IntegrationService integrations;
    private final CouponRedemptionObservationService redemptions;
    private final Clock clock;

    @Autowired
    public IntegrationCouponCollectionService(IntegrationService integrations, CouponRedemptionObservationService redemptions) {
        this(integrations, redemptions, Clock.systemUTC());
    }

    IntegrationCouponCollectionService(IntegrationService integrations, CouponRedemptionObservationService redemptions, Clock clock) {
        this.integrations = integrations;
        this.redemptions = redemptions;
        this.clock = clock;
    }

    /** 호출자가 매장 소유권을 확인한다. 종료일 포함, 한국 날짜 최대 366일. */
    public CouponCollectionStatus status(Long storeId, Long integrationId, LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= 366) {
            throw new CouponCollectionException();
        }
        IntegrationConnectionResponse connection = integrations.getPosConnection(storeId, integrationId);
        Instant asOf = clock.instant();
        CouponCollectionObservation observation = redemptions.observe(storeId, integrationId,
                from.atStartOfDay(KST).toInstant(), to.plusDays(1).atStartOfDay(KST).toInstant(), asOf);
        boolean demo = connection.externalStoreId() != null && connection.externalStoreId().startsWith("DEMO-");
        String provenance = demo ? "DEMO" : observation.pluginUses() > 0 && observation.otherEvents() > 0 ? "MIXED"
                : observation.pluginUses() > 0 ? "PLUGIN_REPORTED" : observation.otherEvents() > 0 ? "UNVERIFIED" : "NONE";
        List<String> reasons = new ArrayList<>(List.of("COLLECTION_RANGE_UNKNOWN", "CANCEL_REFUND_NOT_COLLECTED", "REAL_POS_NOT_VERIFIED"));
        if (observation.pluginUses() + observation.otherEvents() == 0) reasons.add("NO_RECEIVED_RECORDS");
        if (observation.otherEvents() > 0) reasons.add("EVENT_SOURCE_UNVERIFIED");
        if (demo) reasons.add("DEMO_DATA");
        if (connection.status() != IntegrationStatus.CONNECTED) reasons.add("POS_NOT_CONNECTED");
        else if (connection.pluginKeyIssuedAt() == null) reasons.add("PLUGIN_KEY_NOT_ISSUED");
        return new CouponCollectionStatus(storeId, integrationId, from, to, true, false, false,
                observation.pluginUses() + observation.otherEvents() == 0 ? "NOT_RECEIVED" : "PARTIAL",
                provenance, false, false, null, null, observation.lastReceivedAt(),
                observation.pluginUses(), observation.otherEvents(), List.copyOf(reasons));
    }
}
