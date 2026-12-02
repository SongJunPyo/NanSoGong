package com.nansogong.dto;

/**
 * 수요예측 대상 기본 메뉴 (#267). 수요예측 스케줄러(`AgentForecastInputService.build`)가 Python `/forecast` 요청을 만들 때 쓴다.
 *
 * @param menuId   메뉴 번호
 * @param category 메뉴 분류 (모델 피처). 분류를 넣지 않은 메뉴는 null
 */
public record MenuForecastTarget(Long menuId, String category) {}
