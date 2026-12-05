package com.nansogong.dto;

import com.nansogong.model.PurchaseNeedReason;
import com.nansogong.model.PurchaseSuggestSkipReason;

import java.util.List;

/**
 * 발주 신청 결과 (#305 · #463). 품목 하나 = 작업 하나 = 제안 하나 (요청 순서). 작업에 넣지 않은 품목은 skipped 에 사유와 함께.
 * 작업 진행 · 결과 제안은 공통 API(GET /agent/jobs/{jobId} → suggestionId)로 본다.
 */
public record PurchaseSuggestStartResponse(List<Started> started, List<Skipped> skipped) {

    /**
     * 그 품목의 발주 제안 흐름. 셋 중 하나다:
     * - created = true: 새 작업을 시작했다 (job)
     * - created = false · job 있음: 그 품목의 작업이 이미 진행 중이라 그 작업을 돌려줬다
     * - created = false · suggestionId 있음 (job = null): 그 품목에 검토 대기 · 보류 중인 제안이 있어 새로 만들지 않았다 → 그 제안을 보여 준다
     */
    public record Started(Long itemId, String itemName, Long supplierId, String supplierName, boolean created,
                          AgentJobResponse job, Long suggestionId) {}

    /** needReasons = 발주 필요량 사유 (NO_NEED 일 때 왜 필요량이 없는지) */
    public record Skipped(Long itemId, String itemName, PurchaseSuggestSkipReason reason, List<PurchaseNeedReason> needReasons) {}
}
