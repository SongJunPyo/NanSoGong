package com.nansogong.service;

import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.dto.PosPluginCartRequest;
import com.nansogong.dto.PosPluginCoupon;
import com.nansogong.dto.PosPluginCouponUseRequest;
import com.nansogong.dto.PosPluginCouponUseResponse;
import com.nansogong.dto.PosPluginCouponsResponse;
import com.nansogong.exception.CouponException;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponDayOfWeek;
import com.nansogong.model.CouponPosSyncStatus;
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
 * 플러그인이 할인 주문(order.add)을 만든 뒤 사용을 기록한다. 매장은 플러그인이 보낸 merchantId 의 연결된 토스 연동으로만 정한다.
 * <ul>
 *   <li>쿠폰 목록을 받아 가면 플러그인을 기다리던 쿠폰이 POS 반영 완료(SYNCED)가 된다 (CouponPosSyncService.markPickedUp)</li>
 *   <li>쓸 수 있는 쿠폰: SYNCED · 이 연동의 쿠폰 · 운영 기간 안 · 요일 · 시간대(한국 시간, 빈 목록이면 매일 · 하루 종일) · 사용 한도 남음 ·
 *       장바구니에 대상 메뉴(POS 메뉴 연결로 찾은 앱 메뉴)가 있음. 대상 메뉴를 모르는 쿠폰(menuIds 없음)은 쓰지 않는다</li>
 *   <li>할인액: 쿠폰 1번 = 메뉴 1개 할인 (contracts/coupon-suggest maxDiscountAmount 와 같은 기준). 대상 메뉴 줄마다 1개 할인액을 계산해 가장 큰 것.
 *       AMOUNT 는 할인액 그대로, RATE 는 앱 메뉴 판매가(없으면 POS 가격) × 할인율 원 미만 버림. 둘 다 POS 메뉴 1개 가격을 넘지 않는다.
 *       옵션 가격은 할인하지 않는다</li>
 *   <li>사용 한도: min(발행 수량, 사용 한도). 사용 수 = 기록된 USE − CANCEL</li>
 * </ul>
 */
@Slf4j
@Service
public class CouponPosPluginService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    static final String EVENT_PREFIX = "plugin-order:";

    private final IntegrationService integrationService;
    private final MenuService menuService;
    private final CouponPosSyncService couponPosSyncService;
    private final CouponRepository couponRepository;
    private final CouponRedemptionRepository redemptionRepository;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate tx;

    public CouponPosPluginService(IntegrationService integrationService, MenuService menuService, CouponPosSyncService couponPosSyncService,
                                  CouponRepository couponRepository, CouponRedemptionRepository redemptionRepository, JsonMapper jsonMapper,
                                  PlatformTransactionManager transactionManager) {
        this.integrationService = integrationService;
        this.menuService = menuService;
        this.couponPosSyncService = couponPosSyncService;
        this.couponRepository = couponRepository;
        this.redemptionRepository = redemptionRepository;
        this.jsonMapper = jsonMapper;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 장바구니에 지금 쓸 수 있는 쿠폰 (할인 큰 순). 플러그인을 기다리던 쿠폰은 이때 POS 반영 완료가 된다 */
    public PosPluginCouponsResponse applicable(PosPluginCartRequest request, Instant now) {
        PosIntegrationRef ref = integration(request.merchantId());
        return tx.execute(s -> {
            couponPosSyncService.markPickedUp(ref.storeId(), LocalDate.ofInstant(now, KST), now);
            return new PosPluginCouponsResponse(quotes(ref, request.lines(), now, null));
        });
    }

    /** 직원이 고른 쿠폰의 할인을 지금 장바구니로 다시 계산해 확정한다. 그사이 쓸 수 없게 됐으면 409 COUPON_NOT_APPLICABLE */
    public PosPluginCoupon apply(PosPluginCartRequest request, Instant now) {
        if (request.couponId() == null) {
            throw new CouponException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "적용할 쿠폰을 골라 주세요");
        }
        PosIntegrationRef ref = integration(request.merchantId());
        List<PosPluginCoupon> found = tx.execute(s -> quotes(ref, request.lines(), now, request.couponId()));
        if (found == null || found.isEmpty()) {
            throw new CouponException(HttpStatus.CONFLICT, "COUPON_NOT_APPLICABLE", "지금 이 장바구니에는 쓸 수 없는 쿠폰이에요");
        }
        return found.getFirst();
    }

    /**
     * 쿠폰 할인 주문을 만들었다 → 사용 기록 (coupon_redemption USE, external_event_id = plugin-order:{토스 주문 ID}).
     * 주문은 이미 POS 에 있으므로 한도를 넘었어도 기록한다. 같은 주문은 한 번만 남는다 (다시 보내도 200)
     */
    public PosPluginCouponUseResponse use(PosPluginCouponUseRequest request, Instant now) {
        PosIntegrationRef ref = integration(request.merchantId());
        Coupon coupon = couponRepository.findByIdAndStoreId(request.couponId(), ref.storeId())
                .filter(c -> c.getIntegrationId().equals(ref.integrationId()) && c.getPosSyncStatus() == CouponPosSyncStatus.SYNCED)
                .orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "COUPON_NOT_FOUND", "쿠폰을 찾을 수 없어요"));
        boolean recorded = redemptionRepository.insertUse(ref.storeId(), ref.integrationId(), EVENT_PREFIX + request.orderId(),
                coupon.getPosCouponCode(), coupon.getId(), BigDecimal.valueOf(request.discountAmount()), BigDecimal.valueOf(request.orderAmount()), now);
        return new PosPluginCouponUseResponse(recorded);
    }

    private PosIntegrationRef integration(String merchantId) {
        return integrationService.findConnectedTossPlace(merchantId.strip())
                .orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "POS_NOT_CONNECTED", "난소공 앱에 연결된 토스 POS 매장이 아니에요"));
    }

    // ---- 할인 계산 ----

    /** 쿠폰 조건 (승인한 조건 사본에서 읽은 것). menuIds 가 빈 목록이면 매장 전체 메뉴 */
    private record Condition(List<Long> menuIds, String discountType, BigDecimal discountValue, Set<CouponDayOfWeek> days, List<LocalTime[]> times) {}

    private List<PosPluginCoupon> quotes(PosIntegrationRef ref, List<PosPluginCartRequest.Line> lines, Instant now, Long onlyCouponId) {
        ZonedDateTime at = now.atZone(KST);
        LocalDate today = at.toLocalDate();
        List<Coupon> coupons = couponRepository.findByStoreIdAndValidToGreaterThanEqualOrderByValidFromAscIdAsc(ref.storeId(), today).stream()
                .filter(c -> onlyCouponId == null || c.getId().equals(onlyCouponId))
                .filter(c -> c.getPosSyncStatus() == CouponPosSyncStatus.SYNCED && c.getIntegrationId().equals(ref.integrationId())
                        && !c.getValidFrom().isAfter(today))
                .toList();
        if (coupons.isEmpty() || lines.isEmpty()) {
            return List.of();
        }
        Map<String, Long> menuOf = menuService.resolveBaseMenus(ref.storeId(), ref.integrationId(),
                lines.stream().map(PosPluginCartRequest.Line::itemId).toList());
        Map<Long, BigDecimal> prices = menuService.pricesOf(ref.storeId(), new HashSet<>(menuOf.values()));

        List<PosPluginCoupon> result = new ArrayList<>();
        for (Coupon coupon : coupons) {
            Condition condition = condition(coupon);
            if (condition == null || !openNow(condition, at) || usedUp(ref.storeId(), coupon)) continue;
            PosPluginCoupon best = null;
            for (PosPluginCartRequest.Line line : lines) {
                Long menuId = menuOf.get(line.itemId());
                if (menuId == null || !condition.menuIds().isEmpty() && !condition.menuIds().contains(menuId)) continue;
                long discount = discountPerItem(condition, BigDecimal.valueOf(line.unitPrice()), prices.get(menuId));
                if (discount > 0 && (best == null || discount > best.discountAmount())) {
                    String title = line.title() == null || line.title().isBlank() ? null : line.title().strip();
                    best = new PosPluginCoupon(coupon.getId(), coupon.getPosCouponCode(), coupon.getName(), discount, line.itemId(), title,
                            "[난소공] " + coupon.getName());
                }
            }
            if (best != null) result.add(best);
        }
        result.sort(Comparator.comparingLong(PosPluginCoupon::discountAmount).reversed().thenComparing(PosPluginCoupon::couponId));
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

    private boolean usedUp(Long storeId, Coupon coupon) {
        Integer limit = CouponSuggestService.uses(coupon.getIssueQty(), coupon.getUsageLimitQty());
        return limit != null && redemptionRepository.countNetUses(storeId, coupon.getId()) >= limit;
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
