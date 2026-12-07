package com.nansogong.service;

import com.nansogong.dto.AgentAnalysisSettingResponse;
import com.nansogong.dto.AgentSalesAnalysisResult.AnalysisCategory;
import com.nansogong.model.AgentAnalysisSetting;
import com.nansogong.model.AgentAnalysisMode;
import com.nansogong.repository.AgentAnalysisSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 회원별 매출 AI 분석 설정 (#304). 꺼 둔 분석 분류를 회원 × 매장마다 저장한다.
 * 분석은 매장 단위로 모든 분류를 만들고, 이 설정은 결과를 보여 줄 때(AgentAnalysisService.salesResult) 거르는 데에만 쓴다.
 */
@Service
@RequiredArgsConstructor
public class AgentAnalysisSettingService {

    private final StoreService storeService;
    private final AgentAnalysisSettingRepository settingRepository;

    @Transactional(readOnly = true)
    public AgentAnalysisSettingResponse get(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return new AgentAnalysisSettingResponse(List.copyOf(disabledCategories(memberId, storeId)), mode(memberId, storeId));
    }

    /** 꺼 둘 분류 전체를 바꾼다 (같은 값은 하나로, 분류 정의 순서로 저장). 같은 값을 다시 보내도 결과가 같다 */
    @Transactional
    public AgentAnalysisSettingResponse update(Long memberId, Long storeId, Collection<AnalysisCategory> disabled, AgentAnalysisMode mode) {
        storeService.checkOwner(memberId, storeId);
        Set<AnalysisCategory> categories = disabled.isEmpty() ? EnumSet.noneOf(AnalysisCategory.class) : EnumSet.copyOf(disabled);
        String names = categories.stream().map(Enum::name).collect(Collectors.joining(",", "{", "}"));   // enum 이름이라 따옴표가 필요 없다
        AgentAnalysisMode selected = mode == null ? mode(memberId, storeId) : mode;
        settingRepository.upsert(memberId, storeId, names, selected.name());
        return new AgentAnalysisSettingResponse(List.copyOf(categories), selected);
    }

    @Transactional(readOnly = true)
    public AgentAnalysisMode mode(Long memberId, Long storeId) {
        return settingRepository.findByMemberIdAndStoreId(memberId, storeId)
                .map(AgentAnalysisSetting::getMode).orElse(AgentAnalysisMode.BALANCED);
    }

    /**
     * 꺼 둔 분류. 설정이 없으면 빈 집합 (모두 켬). 매장 권한은 부르는 쪽이 확인한다.
     * 저장된 값 중 지금 분류에 없는 이름은 무시한다 (분류가 줄어도 조회가 깨지지 않게)
     */
    @Transactional(readOnly = true)
    public Set<AnalysisCategory> disabledCategories(Long memberId, Long storeId) {
        Set<AnalysisCategory> result = EnumSet.noneOf(AnalysisCategory.class);
        settingRepository.findByMemberIdAndStoreId(memberId, storeId)
                .map(AgentAnalysisSetting::getDisabledCategories)
                .orElse(List.of())
                .forEach(name -> {
                    for (AnalysisCategory category : AnalysisCategory.values()) {
                        if (category.name().equals(name)) {
                            result.add(category);
                        }
                    }
                });
        return result;
    }
}
