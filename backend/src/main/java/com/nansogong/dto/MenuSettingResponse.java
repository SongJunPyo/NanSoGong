package com.nansogong.dto;

import java.math.BigDecimal;

/** 메뉴 설정 (#133). isDefault: 매장이 정하지 않아 서버 기본값을 보여 주는지 */
public record MenuSettingResponse(BigDecimal targetCostRate, boolean isDefault) {}
