package com.nansogong.service;

import com.nansogong.dto.CouponRedemptionRecord;
import com.nansogong.dto.CouponUsageResponse;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponPosSyncStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** 저장된 원장 관측치만 계산한다. 수집 완료·실제 발행량·미정인 부분 환불의 사용 여부를 추정하지 않는다. */
@Component
public class CouponUsageCalculator {
    public CouponUsageResponse calculate(Coupon coupon, List<CouponRedemptionRecord> records) {
        Set<String> reasons = new LinkedHashSet<>(List.of("COLLECTION_NOT_CONNECTED", "PROVENANCE_UNVERIFIED", "ISSUED_COUNT_UNKNOWN"));
        Map<Long, List<CouponRedemptionRecord>> orders = new LinkedHashMap<>();
        Map<Long, Long> useOrder = new HashMap<>();
        long useEvents = 0, reversalEvents = 0;
        Instant lastReceived = null;
        boolean invalid = false;
        for (CouponRedemptionRecord r : records) {
            if (lastReceived == null || lastReceived.isBefore(r.receivedAt())) lastReceived = r.receivedAt();
            if (!Objects.equals(coupon.getId(), r.couponId()) || !Objects.equals(coupon.getIntegrationId(), r.integrationId())
                    || coupon.getPosCouponCode() == null || !coupon.getPosCouponCode().equals(r.posCouponCode())) {
                reasons.add("EVENT_SOURCE_MISMATCH"); invalid = true;
            }
            if (r.eventType().equals("USE")) {
                useEvents++;
                // POS 플러그인 사용(#393)은 토스 주문 하나에 한 번만 남아 판매 주문이 아직 연결되지 않아도 주문이 정해져 있다
                if (r.salesOrderId() == null && !r.pluginOrder()) { reasons.add("ORDER_LINK_MISSING"); invalid = true; }
                if (r.originalRedemptionId() != null || r.discountAmount().signum() < 0 || (r.orderAmount() != null && r.orderAmount().signum() < 0)) {
                    reasons.add("INVALID_USE_RECORD"); invalid = true;
                }
                Long orderKey = r.salesOrderId() == null ? -r.redemptionId() : r.salesOrderId();
                orders.computeIfAbsent(orderKey, key -> new ArrayList<>()).add(r);
                useOrder.put(r.redemptionId(), orderKey);
            } else reversalEvents++;
        }
        Map<Long, List<CouponRedemptionRecord>> reversals = new HashMap<>();
        for (CouponRedemptionRecord r : records) {
            if (r.eventType().equals("USE")) continue;
            Long orderKey = useOrder.get(r.originalRedemptionId());
            if (orderKey == null) { reasons.add("ORIGINAL_USE_MISSING"); invalid = true; continue; }
            if (r.salesOrderId() != null && !Objects.equals(r.salesOrderId(), orderKey)) {
                reasons.add("REVERSAL_ORDER_MISMATCH"); invalid = true;
            }
            reversals.computeIfAbsent(orderKey, key -> new ArrayList<>()).add(r);
        }
        long count = 0;
        BigDecimal discount = BigDecimal.ZERO, sales = BigDecimal.ZERO;
        boolean refundUnknown = false, salesUnknown = false;
        for (var entry : orders.entrySet()) {
            CouponRedemptionRecord use = entry.getValue().getFirst();
            if (entry.getValue().stream().anyMatch(r -> !sameAmount(r.discountAmount(), use.discountAmount()) || !sameAmount(r.orderAmount(), use.orderAmount()))) {
                reasons.add("CONFLICTING_DUPLICATE_USE"); invalid = true;
            }
            if (entry.getValue().size() > 1) {
                // 서로 다른 이벤트는 재전송인지 복수 쿠폰 사용인지 아직 구분할 수 없다 (#239).
                reasons.add("MULTIPLE_USES_PER_ORDER_UNCONFIRMED"); invalid = true;
                continue;
            }
            List<CouponRedemptionRecord> changes = reversals.getOrDefault(entry.getKey(), List.of());
            List<CouponRedemptionRecord> cancels = changes.stream().filter(r -> r.eventType().equals("CANCEL")).toList();
            List<CouponRedemptionRecord> refunds = changes.stream().filter(r -> r.eventType().equals("REFUND")).toList();
            if (!cancels.isEmpty()) {
                // 완전한 원 할인액을 되돌리는 CANCEL만 확정한다. 같은 주문의 동일 취소 재전송은 한 번만 반영한다.
                if (!refunds.isEmpty() || use.discountAmount().signum() <= 0 || cancels.stream().anyMatch(r -> r.discountAmount().compareTo(use.discountAmount().negate()) != 0)) {
                    reasons.add("CANCEL_SEMANTICS_UNCONFIRMED"); invalid = true;
                }
                continue;
            }
            count++;
            BigDecimal netDiscount = use.discountAmount();
            for (CouponRedemptionRecord refund : refunds) {
                if (refund.discountAmount().signum() > 0) { reasons.add("INVALID_REFUND_SIGN"); invalid = true; }
                netDiscount = netDiscount.add(refund.discountAmount());
            }
            if (netDiscount.signum() < 0) { reasons.add("REVERSAL_EXCEEDS_USE"); invalid = true; }
            discount = discount.add(netDiscount);
            if (!refunds.isEmpty()) {
                // order_amount가 잔액·증분·원액 중 무엇인지, 부분 환불 뒤 사용이 남는지는 수집 계약(#239)에서 정한다.
                reasons.add("REFUND_SEMANTICS_UNCONFIRMED"); refundUnknown = true;
            } else if (use.orderAmount() == null) {
                reasons.add("ORDER_AMOUNT_MISSING"); salesUnknown = true;
            } else sales = sales.add(use.orderAmount());
        }
        boolean noRecords = records.isEmpty();
        if (noRecords) reasons.add("NO_RECEIVED_RECORDS");
        if (coupon.getPosSyncStatus() != CouponPosSyncStatus.SYNCED) reasons.add("POS_SYNC_NOT_CONFIRMED");
        String status = noRecords ? "NO_RECORDS" : invalid ? "INCONSISTENT" : refundUnknown || salesUnknown ? "PARTIAL" : "RECORDED_ONLY";
        return new CouponUsageResponse("RECORDED_EVENTS_ONLY", status, "NOT_CONNECTED", "UNVERIFIED", false, false,
                useEvents, reversalEvents, noRecords || invalid || refundUnknown ? null : count,
                noRecords || invalid ? null : discount, noRecords || invalid || refundUnknown || salesUnknown ? null : sales,
                null, null, null, lastReceived, List.copyOf(reasons));
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? a == b : a.compareTo(b) == 0;
    }
}
