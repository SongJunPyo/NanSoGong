package com.nansogong.service;

import com.nansogong.dto.CouponSettingsRequest;
import com.nansogong.dto.CouponSettingsResponse;
import com.nansogong.dto.CouponTimeRange;
import com.nansogong.dto.MenuPosTarget;
import com.nansogong.exception.CouponException;
import com.nansogong.model.CouponGoal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 쿠폰 운영 설정 (구현-2-6 ①, UF-07 1단계, #149)
 * 값은 매장 표의 store.coupon_settings(JSONB)에 둔다. 매장 쪽 계약(StoreService.getCouponSettings · replaceCouponSettings)으로만 읽고 쓴다.
 * JSON 키 (camelCase): goal · monthlyBudget · excludedMenuIds · excludedHours[{start, end}] · readjustLimit
 *   데모 데이터(infra/demo-data/10_account_store.sql)가 먼저 쓴 키 이름을 그대로 쓴다.
 *   예전에 저장된 값이 지금 규칙과 다르면(목표가 한글 문장 등) 읽을 때 그 칸만 비운다 — 다시 저장하면 바로잡힌다.
 */
@Service
@RequiredArgsConstructor
public class CouponSettingsService {
    /** 설정이 없을 때 AI 재조정 한도. 코드 최대값과 같다 (#145 "#41 과 맞춘 내용" 2) */
    public static final int DEFAULT_READJUST_LIMIT = 2;
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final StoreService storeService;
    private final MenuService menuService;

    @Transactional(readOnly = true)
    public CouponSettingsResponse get(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return forStore(storeId);
    }

    /** 서버 안에서 부르는 조회 (쿠폰 제안 맥락 · 검증). 매장 권한은 부르는 쪽이 확인했다 */
    @Transactional(readOnly = true)
    public CouponSettingsResponse forStore(Long storeId) {
        return storeService.getCouponSettings(storeId)
                .map(CouponSettingsService::read)
                .orElseGet(() -> new CouponSettingsResponse(false, null, null, List.of(), List.of(), DEFAULT_READJUST_LIMIT));
    }

    @Transactional
    public CouponSettingsResponse update(Long memberId, Long storeId, CouponSettingsRequest request) {
        storeService.checkOwner(memberId, storeId);
        for (CouponTimeRange range : request.excludedHours()) {
            if (!range.start().isBefore(range.end())) {
                throw new CouponException(HttpStatus.BAD_REQUEST, "COUPON_SETTINGS_INVALID",
                        "제외 시간대는 시작이 끝보다 빨라야 해요. 자정을 넘으면 두 구간으로 나눠 주세요");
            }
        }
        List<Long> menuIds = List.copyOf(new LinkedHashSet<>(request.excludedMenuIds()));
        Map<Long, MenuPosTarget> menus = menuService.findPosTargets(storeId, menuIds);
        for (Long menuId : menuIds) {
            MenuPosTarget menu = menus.get(menuId);
            if (menu == null || menu.isOption()) {
                throw new CouponException(HttpStatus.BAD_REQUEST, "COUPON_EXCLUDED_MENU_INVALID",
                        "제외 메뉴는 이 매장의 기본 메뉴만 고를 수 있어요: " + menuId);
            }
        }

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("goal", request.goal().name());
        json.put("monthlyBudget", request.monthlyBudget());
        json.put("excludedMenuIds", menuIds);
        json.put("excludedHours", request.excludedHours().stream()
                .map(r -> Map.of("start", r.start().format(HH_MM), "end", r.end().format(HH_MM)))
                .toList());
        json.put("readjustLimit", request.readjustLimit());
        storeService.replaceCouponSettings(storeId, json);
        return read(json);
    }

    /** 저장된 JSON → 응답. 형식이 맞지 않는 칸은 비운다 (예전 데모 값 대비) */
    static CouponSettingsResponse read(Map<String, Object> json) {
        CouponGoal goal = null;
        if (json.get("goal") instanceof String text) {
            try {
                goal = CouponGoal.valueOf(text);
            } catch (IllegalArgumentException ignored) {
                // 예전 한글 문장 목표("한가한 시간대 매출") → 다시 고르게 비운다
            }
        }
        BigDecimal budget = json.get("monthlyBudget") instanceof Number n ? new BigDecimal(n.toString()) : null;

        List<Long> menuIds = new ArrayList<>();
        if (json.get("excludedMenuIds") instanceof List<?> list) {
            for (Object id : list) {
                if (id instanceof Number n) menuIds.add(n.longValue());
            }
        }
        List<CouponTimeRange> hours = new ArrayList<>();
        if (json.get("excludedHours") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m && m.get("start") instanceof String s && m.get("end") instanceof String e) {
                    try {
                        hours.add(new CouponTimeRange(LocalTime.parse(s), LocalTime.parse(e)));
                    } catch (DateTimeParseException ignored) {
                        // 형식이 다른 옛 값은 건너뛴다
                    }
                }
            }
        }
        int limit = json.get("readjustLimit") instanceof Number n && n.intValue() >= 1 && n.intValue() <= DEFAULT_READJUST_LIMIT
                ? n.intValue() : DEFAULT_READJUST_LIMIT;
        return new CouponSettingsResponse(true, goal, budget, List.copyOf(menuIds), List.copyOf(hours), limit);
    }
}
