package com.nansogong.service;

import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchaseSuggestStartRequest;
import com.nansogong.dto.PurchaseSuggestStartResponse;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSuggestSkipReason;
import com.nansogong.model.SuggestionType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * AI 발주 제안 시작 (#305, 구현-3-8 · UF-12). 거래처 하나 = 작업 하나 = 제안 하나 (승인 뒤 발주 하나, #162 정할 것 3).
 * 여러 거래처 품목을 고르면 거래처별로 작업을 나눠 시작한다. 단골 가게(MANUAL) · 주 거래처 없음 · 필요량 없음은 작업에 넣지 않고 사유를 준다.
 * 작업 행 request_params = { supplierId, itemIds }, 작업 입력은 빈 객체 (contracts/purchase-suggest/README.md).
 * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다).
 */
@Service
@RequiredArgsConstructor
public class PurchaseSuggestService {

    private final StoreService storeService;
    private final PurchaseNeedService purchaseNeedService;
    private final AgentJobStartService agentJobStartService;      // AI 작업 시작은 에이전트 쪽 service 로만
    private final AgentSuggestionService agentSuggestionService;
    private final AgentJobService agentJobService;

    /** 업무 키 앞부분: purchase:store:{매장}:supplier:{거래처}: (끝의 ':' 까지 넣어 거래처 3 과 30 이 섞이지 않게) */
    static String workflowKeyPrefix(Long storeId, Long supplierId) {
        return "purchase:store:" + storeId + ":supplier:" + supplierId + ":";
    }

    /**
     * 발주 제안 업무 키 = purchase:store:{매장}:supplier:{거래처}:{그 거래처에서 가장 최근에 결정(승인 · 반려)된 발주 제안 번호, 없으면 0}.
     * 결정 전에는 키가 그대로라 다시 눌러도 진행 중인 작업 하나, 다시 추천받으면 같은 업무의 새 버전(옛 버전은 대체됨)이다.
     * 승인 · 반려하면 그 거래처의 다음 추천은 새 키 → 같은 거래처에 하루 두 번 발주할 수 있다. 다른 거래처의 결정으로는 바뀌지 않는다
     * (매장 전체 번호를 쓰면 같은 거래처에 결정 전 제안이 둘 생기고, 둘 다 승인하면 두 번 주문된다)
     */
    String workflowKey(Long storeId, Long supplierId) {
        String prefix = workflowKeyPrefix(storeId, supplierId);
        return prefix + agentSuggestionService.latestDecidedId(storeId, SuggestionType.PURCHASE, prefix).orElse(0L);
    }

    /**
     * 시작. itemIds 가 없으면 발주 필요 목록에서 필요량이 있는 품목 전부, 있으면 그 품목들 (없거나 다른 매장 · 사용 중지 품목이면 404).
     * 같은 거래처 작업이 진행 중이면 새로 만들지 않고 그 작업을 준다 (created = false). 이번에 고른 품목 중 그 작업에 없는 것은
     * skipped(JOB_IN_PROGRESS)에 넣는다. 남의 매장이면 403.
     * Python 에 넘기지 못하면 AgentJobStartService 가 503 · 500 을 던진다 — 그 전에 시작한 거래처 작업은 남고, 다시 누르면 그 작업을 준다
     */
    public PurchaseSuggestStartResponse start(Long memberId, Long storeId, PurchaseSuggestStartRequest request) {
        storeService.checkOwner(memberId, storeId);
        List<Long> ids = request == null || request.itemIds() == null ? List.of() : List.copyOf(new LinkedHashSet<>(request.itemIds()));
        List<PurchaseNeedResponse> needs;
        if (ids.isEmpty()) {
            needs = purchaseNeedService.getNeeds(memberId, storeId).stream().filter(need -> positive(need.needQty())).toList();
        } else {
            needs = purchaseNeedService.needsOf(storeId, ids);
            if (needs.size() != ids.size()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "품목을 찾을 수 없어요 (사용 중지된 품목은 추천받을 수 없어요)");
            }
        }

        List<PurchaseSuggestStartResponse.Skipped> skipped = new ArrayList<>();
        Map<Long, List<PurchaseNeedResponse>> bySupplier = new TreeMap<>();
        for (PurchaseNeedResponse need : needs) {
            PurchaseSuggestSkipReason reason = !positive(need.needQty()) ? PurchaseSuggestSkipReason.NO_NEED
                    : need.supplierId() == null ? PurchaseSuggestSkipReason.NO_SUPPLIER
                    : need.orderChannel() == PurchaseOrderChannel.MANUAL ? PurchaseSuggestSkipReason.MANUAL_SUPPLIER
                    : null;
            if (reason != null) {
                skipped.add(new PurchaseSuggestStartResponse.Skipped(need.itemId(), need.name(), reason, need.reasons()));
            } else {
                bySupplier.computeIfAbsent(need.supplierId(), id -> new ArrayList<>()).add(need);
            }
        }

        List<PurchaseSuggestStartResponse.Job> jobs = new ArrayList<>();
        bySupplier.forEach((supplierId, items) -> {
            List<Long> itemIds = items.stream().map(PurchaseNeedResponse::itemId).sorted().toList();
            Map<String, Object> params = Map.of("supplierId", supplierId, "itemIds", itemIds);
            AgentJobStartService.Started started = agentJobStartService.start(storeId, memberId, AgentJobType.PURCHASE_SUGGEST,
                    workflowKey(storeId, supplierId), params, Map.of());
            jobs.add(new PurchaseSuggestStartResponse.Job(supplierId, items.get(0).supplierName(), started.created(), started.job()));
            if (!started.created()) {
                // 진행 중인 작업은 그때 고른 품목만 다룬다 → 이번에 새로 고른 품목이 조용히 빠지지 않게 알린다
                Set<Long> covered = new HashSet<>(agentJobService.purchaseItemIdsOf(started.job().jobId()));
                items.stream().filter(need -> !covered.contains(need.itemId()))
                        .forEach(need -> skipped.add(new PurchaseSuggestStartResponse.Skipped(need.itemId(), need.name(),
                                PurchaseSuggestSkipReason.JOB_IN_PROGRESS, need.reasons())));
            }
        });
        return new PurchaseSuggestStartResponse(List.copyOf(jobs), List.copyOf(skipped));
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
