package com.nansogong.dto;

import java.time.LocalDate;

/** 출처 메타데이터다. demoThrough는 은행 수집 완료일이 아니다. */
public record IntegrationFinancialOriginResponse(String source, LocalDate demoThrough) {}
