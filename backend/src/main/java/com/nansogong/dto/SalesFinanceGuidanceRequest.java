package com.nansogong.dto;

import jakarta.validation.constraints.AssertTrue;

/** 조회 조건의 기본값·타입·기간은 controller의 @Valid 바인딩에서 확인한다. */
public record SalesFinanceGuidanceRequest(Integer days, Purpose purpose, Prerequisite prerequisite) {
    public enum Purpose { OPERATING, INTERIOR, REFINANCE }
    public enum Prerequisite { UNKNOWN, MET, NOT_MET }

    public SalesFinanceGuidanceRequest {
        days = days == null ? 7 : days;
        purpose = purpose == null ? Purpose.OPERATING : purpose;
        prerequisite = prerequisite == null ? Prerequisite.UNKNOWN : prerequisite;
    }

    @AssertTrue(message = "기간은 7일 또는 30일로 선택해 주세요")
    public boolean isSupportedPeriod() {
        return days == 7 || days == 30;
    }
}
