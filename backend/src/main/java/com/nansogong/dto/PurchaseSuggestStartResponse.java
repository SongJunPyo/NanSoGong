package com.nansogong.dto;

import com.nansogong.model.PurchaseNeedReason;
import com.nansogong.model.PurchaseSuggestSkipReason;

import java.util.List;

/**
 * 발주 제안 시작 결과 (#305). 거래처 하나 = 작업 하나 (거래처 번호 순). 작업에 넣지 않은 품목은 skipped 에 사유와 함께.
 * 작업 진행 · 결과 제안은 공통 API(GET /agent/jobs/{jobId} → suggestionId)로 본다.
 */
public record PurchaseSuggestStartResponse(List<Job> jobs, List<Skipped> skipped) {

    /** created = false 면 같은 거래처 작업이 이미 진행 중이라 그 작업을 돌려준 것이다 */
    public record Job(Long supplierId, String supplierName, boolean created, AgentJobResponse job) {}

    /** needReasons = 발주 필요량 사유 (NO_NEED 일 때 왜 필요량이 없는지) */
    public record Skipped(Long itemId, String itemName, PurchaseSuggestSkipReason reason, List<PurchaseNeedReason> needReasons) {}
}
