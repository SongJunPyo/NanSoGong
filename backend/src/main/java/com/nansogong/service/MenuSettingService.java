package com.nansogong.service;

import com.nansogong.dto.MenuGroupCostRatesRequest;
import com.nansogong.dto.MenuSettingResponse;
import com.nansogong.model.MenuSetting;
import com.nansogong.repository.MenuSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 메뉴 설정: 추천 판매가에 쓰는 목표 원가율 (#133 신메뉴 · #185 메뉴 개선).
 * 기본 목표 원가율을 정하지 않았으면 서버 기본값(30%), 그룹별 값을 정하지 않았으면 기본 목표 원가율을 쓴다.
 * 에이전트 쪽 service 를 부르지 않는다 (제안 저장 전 확인이 이 설정을 읽어서, 서로 부르는 고리가 생기지 않게).
 */
@Service
@RequiredArgsConstructor
public class MenuSettingService {

    /** 매장이 목표 원가율을 정하지 않았을 때 쓰는 값 % */
    public static final BigDecimal DEFAULT_TARGET_COST_RATE = new BigDecimal("30.00");

    private final StoreService storeService;
    private final MenuSettingRepository settingRepository;

    @Transactional(readOnly = true)
    public MenuSettingResponse get(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return settingOf(storeId);
    }

    /** 기본 목표 원가율 저장. 그룹별 값은 그대로 둔다 */
    @Transactional
    public MenuSettingResponse updateTargetCostRate(Long memberId, Long storeId, BigDecimal targetCostRate) {
        storeService.checkOwner(memberId, storeId);
        settingRepository.upsert(storeId, scaled(targetCostRate));   // 첫 저장을 동시에 해도 행은 하나 (INSERT … ON CONFLICT)
        return settingOf(storeId);
    }

    /** 그룹별 목표 원가율 저장 (#185). 세 칸을 한 번에 바꾼다 (null 은 비운다). 기본 목표 원가율은 그대로 둔다 */
    @Transactional
    public MenuSettingResponse updateGroupRates(Long memberId, Long storeId, MenuGroupCostRatesRequest request) {
        storeService.checkOwner(memberId, storeId);
        settingRepository.upsertGroupRates(storeId, scaled(request.drinkCostRate()), scaled(request.milkDrinkCostRate()),
                scaled(request.dessertCostRate()));
        return settingOf(storeId);
    }

    /** 매장 설정 (서버 안에서 부른다. 매장 권한은 부르는 쪽이 확인한다) */
    @Transactional(readOnly = true)
    public MenuSettingResponse settingOf(Long storeId) {
        return settingRepository.findByStoreId(storeId)
                .map(MenuSettingService::response)
                .orElse(new MenuSettingResponse(DEFAULT_TARGET_COST_RATE, true, null, null, null));
    }

    private static MenuSettingResponse response(MenuSetting s) {
        boolean isDefault = s.getTargetCostRate() == null;
        return new MenuSettingResponse(isDefault ? DEFAULT_TARGET_COST_RATE : s.getTargetCostRate(), isDefault,
                s.getDrinkCostRate(), s.getMilkDrinkCostRate(), s.getDessertCostRate());
    }

    private static BigDecimal scaled(BigDecimal rate) {
        return rate == null ? null : rate.setScale(2, RoundingMode.UNNECESSARY);   // @Digits 로 소수 둘째 자리까지만 들어온다
    }
}
