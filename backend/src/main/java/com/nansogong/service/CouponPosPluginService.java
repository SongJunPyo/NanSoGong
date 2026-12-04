package com.nansogong.service;

import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.dto.PosPluginCaller;
import com.nansogong.dto.PosPluginCouponCartRequest;
import com.nansogong.dto.PosPluginCouponReleaseRequest;
import com.nansogong.dto.PosPluginCouponResponse;
import com.nansogong.dto.PosPluginCouponUseRequest;
import com.nansogong.dto.PosPluginCouponUseResponse;
import com.nansogong.dto.PosPluginCouponsResponse;
import com.nansogong.exception.CouponException;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponDayOfWeek;
import com.nansogong.model.CouponPosSyncStatus;
import com.nansogong.repository.CouponApplyHoldRepository;
import com.nansogong.repository.CouponRedemptionRepository;
import com.nansogong.repository.CouponRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 토스 POS 플러그인 쿠폰 적용 (#393 · UF-07 7 · UF-08). 플러그인이 장바구니를 보내면 지금 쓸 수 있는 쿠폰과 할인액을 계산하고,
 * 플러그인이 할인 주문(order.add)을 만든 뒤 사용을 기록한다.
 * 매장은 플러그인 키를 발급한 연결된 토스 연동(PosPluginCaller)으로만 정한다. 요청의 merchantId 가 그 연동의 가맹점 ID 와 다르면 403.
 * <ul>
 *   <li>쿠폰 목록을 받아 가면 이 연동의 플러그인을 기다리던 쿠폰이 POS 반영 완료(SYNCED)가 된다 (CouponPosSyncService.markPickedUp)</li>
 *   <li>쓸 수 있는 쿠폰: SYNCED · 이 연동의 쿠폰 · 운영 기간 안 · 요일 · 시간대(한국 시간, 빈 목록이면 매일 · 하루 종일) · 사용 한도 남음 ·
 *       장바구니에 대상 메뉴가 있음. 대상 메뉴는 상품 이름(PosMenuClient.menuCode, 판매 수집과 같은 기준)의 POS 메뉴 연결로 찾는다.
 *       대상 메뉴를 모르는 쿠폰(menuIds 없음)은 쓰지 않는다</li>
 *   <li>할인액: 쿠폰 1번 = 메뉴 1개 할인 (contracts/coupon-suggest maxDiscountAmount 와 같은 기준). 대상 메뉴 줄마다 1개 할인액을 계산해 가장 큰 것.
 *       AMOUNT 는 할인액 그대로, RATE 는 앱 메뉴 판매가(없으면 POS 가격) × 할인율 원 미만 버림. 둘 다 POS 메뉴 1개 가격을 넘지 않는다.
 *       옵션 가격은 할인하지 않는다</li>
 *   <li>사용 한도: min(발행 수량, 사용 한도). 사용 수 = 기록된 사용(되돌린 것이 확실한 것은 뺌) + 지금 잡혀 있는 적용 예약</li>
 *   <li>적용(/apply)은 쿠폰 행을 잠그고 한도를 확인한 뒤 1회분을 {@link #HOLD_TTL} 동안 잡는다 (coupon_apply_hold). 여러 POS 가 동시에 적용해도 한도를 넘지 않는다.
 *       /use 가 잡은 값(할인액)으로 사용을 기록하고, 주문을 못 만들면 /release 로 푼다. 아무것도 안 오면 시간이 지나 풀린다</li>
 * </ul>
 */
@Slf4j
@Service
public class CouponPosPluginService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    static final String EVENT_PREFIX = "plugin-order:";
    /** 적용 예약을 잡아 두는 시간. 플러그인이 주문을 만들고(order.add) 사용을 보내기까지 충분히 길게 */
    static final Duration HOLD_TTL = Duration.ofMinutes(5);

    private final MenuService menuService;
    private final CouponPosSyncService couponPosSyncService;
    private final CouponRepository couponRepository;
    private final CouponRedemptionRepository redemptionRepository;
    private final CouponApplyHoldRepository holdRepository;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate tx;

    public CouponPosPluginService(MenuService menuService, CouponPosSyncService couponPosSyncService, CouponRepository couponRepository,
                                  CouponRedemptionRepository redemptionRepository, CouponApplyHoldRepository holdRepository,
                                  JsonMapper jsonMapper, PlatformTransactionManager transactionManager) {
        this.menuService = menuService;
        this.couponPosSyncService = couponPosSyncService;
        this.couponRepository = couponRepository;
        this.redemptionRepository = redemptionRepository;
        this.holdRepository = holdRepository;
        this.jsonMapper = jsonMapper;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 장바구니에 지금 쓸 수 있는 쿠폰 (할인 큰 순). 이 연동의 플러그인을 기다리던 쿠폰은 이때 POS 반영 완료가 된다 */
    public PosPluginCouponsResponse applicable(PosPluginCaller caller, PosPluginCouponCartRequest request, Instant now) {
        PosIntegrationRef ref = ref(caller, request.merchantId());
        return tx.execute(s -> {
            couponPosSyncService.markPickedUp(ref.storeId(), ref.integrationId(), LocalDate.ofInstant(now, KST), now);
            return new PosPluginCouponsResponse(quotes(ref, request.lines(), now, null));
        });
    }

    /**
     * 직원이 고른 쿠폰의 할인을 지금 장바구니로 다시 계산해 확정하고 사용 한도 1회분을 잡는다 (응답 holdId).
     * 그사이 쓸 수 없게 됐거나 한도가 다 잡혔으면 409 COUPON_NOT_APPLICABLE
     */
    public PosPluginCouponResponse apply(PosPluginCaller caller, PosPluginCouponCartRequest request, Instant now) {
        if (request.couponId() == null) {
            throw new CouponException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "적용할 쿠폰을 골라 주세요");
        }
        PosIntegrationRef ref = ref(caller, request.merchantId());
        return tx.execute(s -> {
            holdRepository.lockCoupon(request.couponId());      // 같은 쿠폰의 한도 확인 · 예약은 한 번에 하나만
            List<PosPluginCouponResponse> found = quotes(ref, request.lines(), now, request.couponId());
            if (found.isEmpty()) {
                throw new CouponException(HttpStatus.CONFLICT, "COUPON_NOT_APPLICABLE", "지금 이 장바구니에는 쓸 수 없는 쿠폰이에요");
            }
            PosPluginCouponResponse coupon = found.getFirst();
            long holdId = holdRepository.insert(ref.storeId(), ref.integrationId(), coupon.couponId(),
                    BigDecimal.valueOf(coupon.discountAmount()), now.plus(HOLD_TTL));
            return coupon.withHold(holdId);
        });
    }

    /**
     * 쿠폰 할인 주문을 만들었다 → 사용 기록 (coupon_redemption USE, external_event_id = plugin-order:{토스 주문 ID}).
     * 할인액은 /apply 가 잡아 둔 값이다. 예약이 만료된 뒤 와도 주문은 이미 POS 에 있으므로 기록한다. 같은 주문은 한 번만 남는다 (다시 보내도 200).
     * 이 연동의 예약이 아니면 404 HOLD_NOT_FOUND, 푼 예약 · 다른 주문에 쓴 예약이면 409.
     * 같은 주문의 기존 기록과 내용이 다르면 409 COUPON_EVENT_CONFLICT. 기존 기록은 두고, 아직 안 쓴 예약은 푼다 (플러그인이 다시 보내지 않으므로)
     */
    public PosPluginCouponUseResponse use(PosPluginCaller caller, PosPluginCouponUseRequest request, Instant now) {
        PosIntegrationRef ref = ref(caller, request.merchantId());
        String orderId = request.orderId().strip();
        UseOutcome outcome = tx.execute(s -> {
            Coupon coupon = couponRepository.findByIdAndStoreId(request.couponId(), ref.storeId())
                    .filter(c -> c.getIntegrationId().equals(ref.integrationId()))
                    .orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "COUPON_NOT_FOUND", "쿠폰을 찾을 수 없어요"));
            CouponApplyHoldRepository.Hold hold = hold(ref, request.holdId(), coupon.getId());
            if (hold.released()) {
                throw new CouponException(HttpStatus.CONFLICT, "HOLD_RELEASED", "주문을 만들지 못해 이미 취소한 쿠폰 적용이에요");
            }
            if (hold.usedOrderId() != null && !hold.usedOrderId().equals(orderId)) {
                throw new CouponException(HttpStatus.CONFLICT, "HOLD_ALREADY_USED", "다른 주문에 이미 쓴 쿠폰 적용이에요");
            }
            boolean recorded = redemptionRepository.insertUse(ref.storeId(), ref.integrationId(), EVENT_PREFIX + orderId,
                    coupon.getPosCouponCode(), coupon.getId(), hold.discountAmount(), request.orderAmount(), now);
            if (!recorded) {
                var existing = redemptionRepository.findUseEvent(ref.storeId(), ref.integrationId(), EVENT_PREFIX + orderId);
                String conflict = existing.isEmpty() ? "같은 주문의 쿠폰 사용 기록을 확인할 수 없어요"
                        : !"USE".equals(existing.get().eventType()) || !coupon.getId().equals(existing.get().couponId())
                        || !coupon.getPosCouponCode().equals(existing.get().posCouponCode())
                        || existing.get().discountAmount().compareTo(hold.discountAmount()) != 0
                        || existing.get().orderAmount() == null || existing.get().orderAmount().compareTo(request.orderAmount()) != 0
                        ? "같은 주문에 다른 쿠폰 사용 기록이 있어요" : null;
                if (conflict != null) {
                    if (hold.usedOrderId() == null) {
                        holdRepository.release(hold.id(), now);    // 예외로 던지면 되돌려지므로 커밋한 뒤 409 를 준다
                    }
                    return new UseOutcome(null, conflict, coupon.getId(), hold.id());
                }
            }
            if (hold.usedOrderId() == null) {
                holdRepository.markUsed(hold.id(), orderId);
            }
            return new UseOutcome(new PosPluginCouponUseResponse(recorded), null, coupon.getId(), hold.id());
        });
        if (outcome.conflict() != null) {
            throw eventConflict(ref, outcome.couponId(), outcome.holdId(), outcome.conflict());
        }
        return outcome.response();
    }

    private record UseOutcome(PosPluginCouponUseResponse response, String conflict, Long couponId, long holdId) {}

    /** 플러그인은 이 409 를 받으면 큐에서 지우므로 서버에 흔적을 남긴다 (주문 ID 는 넣지 않는다) */
    private static CouponException eventConflict(PosIntegrationRef ref, Long couponId, long holdId, String message) {
        log.warn("POS 플러그인: 쿠폰 사용 기록 충돌로 버림 storeId={} integrationId={} couponId={} holdId={}",
                ref.storeId(), ref.integrationId(), couponId, holdId);
        return new CouponException(HttpStatus.CONFLICT, "COUPON_EVENT_CONFLICT", message);
    }

    /** 할인 주문을 만들지 못했다 → 잡아 둔 한도를 푼다. 이미 풀었으면 그대로 (다시 보내도 같다). 사용으로 기록된 예약이면 409 HOLD_ALREADY_USED */
    public void release(PosPluginCaller caller, PosPluginCouponReleaseRequest request, Instant now) {
        PosIntegrationRef ref = ref(caller, request.merchantId());
        tx.executeWithoutResult(s -> {
            CouponApplyHoldRepository.Hold hold = hold(ref, request.holdId(), null);
            if (hold.usedOrderId() != null) {
                throw new CouponException(HttpStatus.CONFLICT, "HOLD_ALREADY_USED", "이미 주문에 쓴 쿠폰 적용이에요");
            }
            if (!hold.released()) {
                holdRepository.release(hold.id(), now);
            }
        });
    }

    /** 이 연동의 예약 (잠근다). couponId 를 주면 그 쿠폰의 예약이어야 한다 */
    private CouponApplyHoldRepository.Hold hold(PosIntegrationRef ref, Long holdId, Long couponId) {
        return holdRepository.lock(holdId, ref.storeId(), ref.integrationId())
                .filter(h -> couponId == null || h.couponId() == couponId)
                .orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "쿠폰 적용 기록을 찾을 수 없어요"));
    }

    /** 플러그인 키를 발급한 연동의 가맹점과 요청의 가맹점이 같아야 한다 (다른 매장의 키를 옮겨 쓰는 것을 막는다) */
    private static PosIntegrationRef ref(PosPluginCaller caller, String merchantId) {
        if (!caller.merchantId().equals(merchantId.strip())) {
            throw new CouponException(HttpStatus.FORBIDDEN, "PLUGIN_KEY_MISMATCH", "이 매장에서 발급한 플러그인 키가 아니에요. 난소공 앱에서 이 매장의 키를 발급해 넣어 주세요");
        }
        return caller.ref();
    }

    // ---- 할인 계산 ----

    /** 쿠폰 조건 (승인한 조건 사본에서 읽은 것). menuIds 가 빈 목록이면 매장 전체 메뉴 */
    private record Condition(List<Long> menuIds, String discountType, BigDecimal discountValue, Set<CouponDayOfWeek> days, List<LocalTime[]> times) {}

    private List<PosPluginCouponResponse> quotes(PosIntegrationRef ref, List<PosPluginCouponCartRequest.Line> lines, Instant now, Long onlyCouponId) {
        ZonedDateTime at = now.atZone(KST);
        LocalDate today = at.toLocalDate();
        List<Coupon> coupons = couponRepository.findByStoreIdAndValidToGreaterThanEqualOrderByValidFromAscIdAsc(ref.storeId(), today).stream()
                .filter(c -> onlyCouponId == null || c.getId().equals(onlyCouponId))
                .filter(c -> c.isActive() && c.getPosSyncStatus() == CouponPosSyncStatus.SYNCED && c.getIntegrationId().equals(ref.integrationId())
                        && !c.getValidFrom().isAfter(today))
                .toList();
        if (coupons.isEmpty() || lines.isEmpty()) {
            return List.of();
        }
        Map<String, Long> menuOf = menuService.resolveBaseMenus(ref.storeId(), ref.integrationId(),
                lines.stream().map(l -> PosMenuClient.menuCode(l.title())).toList());
        Map<Long, BigDecimal> prices = menuService.pricesOf(ref.storeId(), new HashSet<>(menuOf.values()));

        List<PosPluginCouponResponse> result = new ArrayList<>();
        for (Coupon coupon : coupons) {
            Condition condition = condition(coupon);
            if (condition == null || !openNow(condition, at) || usedUp(ref.storeId(), coupon, now)) continue;
            PosPluginCouponResponse best = null;
            for (PosPluginCouponCartRequest.Line line : lines) {
                Long menuId = menuOf.get(PosMenuClient.menuCode(line.title()));
                if (menuId == null || !condition.menuIds().isEmpty() && !condition.menuIds().contains(menuId)) continue;
                long discount = discountPerItem(condition, BigDecimal.valueOf(line.unitPrice()), prices.get(menuId));
                if (discount > 0 && (best == null || discount > best.discountAmount())) {
                    best = new PosPluginCouponResponse(coupon.getId(), coupon.getPosCouponCode(), coupon.getName(), discount, line.itemId(),
                            line.title().strip(), "[난소공] " + coupon.getName(), null);
                }
            }
            if (best != null) result.add(best);
        }
        result.sort(Comparator.comparingLong(PosPluginCouponResponse::discountAmount).reversed().thenComparing(PosPluginCouponResponse::couponId));
        return result;
    }

    /** 메뉴 1개 할인액 (원). POS 메뉴 1개 가격을 넘지 않는다 */
    static long discountPerItem(Condition condition, BigDecimal posPrice, BigDecimal appPrice) {
        BigDecimal discount;
        if ("AMOUNT".equals(condition.discountType())) {
            discount = condition.discountValue().setScale(0, RoundingMode.FLOOR);
        } else {
            BigDecimal base = appPrice == null || appPrice.compareTo(posPrice) > 0 ? posPrice : appPrice;
            discount = base.multiply(condition.discountValue()).divide(HUNDRED, 0, RoundingMode.FLOOR);
        }
        return discount.min(posPrice).max(BigDecimal.ZERO).longValueExact();
    }

    private static boolean openNow(Condition condition, ZonedDateTime at) {
        if (!condition.days().isEmpty() && !condition.days().contains(CouponDayOfWeek.from(at.getDayOfWeek()))) return false;
        if (condition.times().isEmpty()) return true;
        LocalTime time = at.toLocalTime();
        return condition.times().stream().anyMatch(t -> !time.isBefore(t[0]) && time.isBefore(t[1]));
    }

    private boolean usedUp(Long storeId, Coupon coupon, Instant now) {
        Integer limit = CouponSuggestService.uses(coupon.getIssueQty(), coupon.getUsageLimitQty());
        return limit != null && redemptionRepository.countNetUses(storeId, coupon.getId()) + holdRepository.countActive(coupon.getId(), now) >= limit;
    }

    /** 승인한 조건 사본(지금 키: menuIds · discountType · discountValue · daysOfWeek · timeRanges)을 읽는다. 읽을 수 없으면 null (쓰지 않는다) */
    private Condition condition(Coupon coupon) {
        try {
            JsonNode c = jsonMapper.readTree(coupon.getConditions());
            if (c == null || !c.isObject() || !c.path("menuIds").isArray()) return null;
            List<Long> menuIds = new ArrayList<>();
            for (JsonNode id : c.path("menuIds")) {
                if (!id.isIntegralNumber()) return null;
                menuIds.add(id.asLong());
            }
            String type = c.path("discountType").asString(null);
            BigDecimal value = c.path("discountValue").isNumber() ? c.path("discountValue").decimalValue()
                    : c.path("discountValue").isString() ? new BigDecimal(c.path("discountValue").asString().strip()) : null;
            if (!"AMOUNT".equals(type) && !"RATE".equals(type) || value == null || value.signum() <= 0) return null;
            Set<CouponDayOfWeek> days = new HashSet<>();
            for (JsonNode day : c.path("daysOfWeek")) {
                days.add(CouponDayOfWeek.valueOf(day.asString().toUpperCase(Locale.ROOT)));
            }
            List<LocalTime[]> times = new ArrayList<>();
            for (JsonNode t : c.path("timeRanges")) {
                times.add(new LocalTime[]{LocalTime.parse(t.path("start").asString()), LocalTime.parse(t.path("end").asString())});
            }
            return new Condition(List.copyOf(menuIds), type, value, days, times);
        } catch (RuntimeException e) {   // JSON · 숫자 · 요일 · 시간 형식 오류 (DateTimeParseException · NumberFormatException 포함)
            log.warn("POS 플러그인: 쿠폰 조건을 읽지 못해 쓰지 않음 couponId={}", coupon.getId());
            return null;
        }
    }
}
