package com.nansogong.dto;

import com.nansogong.model.CouponIssueCode;

/** 사전 점검 · 검증 실패 항목. menuId 는 메뉴와 무관하면 null, message 는 사장님에게 그대로 보여 줄 수 있는 문장 */
public record CouponIssue(CouponIssueCode code, Long menuId, String message) {}
