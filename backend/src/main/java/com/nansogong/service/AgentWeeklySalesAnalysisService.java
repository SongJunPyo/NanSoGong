package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSalesAnalysisResponse;
import com.nansogong.dto.AgentSalesAnalysisResult;
import com.nansogong.dto.AgentWeeklySalesAnalysisResponse;
import com.nansogong.dto.AgentWeeklySalesAnalysisResponse.Status;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.repository.AgentJobRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class AgentWeeklySalesAnalysisService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private final StoreService storeService;
    private final IntegrationService integrationService;
    private final SalesSummaryService salesSummaryService;
    private final AgentJobRepository jobs;
    private final AgentJobStartService startService;
    private final AgentAnalysisService analysisService;
    private final AppProperties props;

    static AgentAnalysisService.SalesPeriods period(Instant now) {
        LocalDate monday = now.atZone(KST).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return AgentAnalysisService.SalesPeriods.of(monday.minusWeeks(1), monday.minusDays(1), monday.minusWeeks(2), monday.minusDays(8));
    }

    private static Instant scheduledFor(AgentAnalysisService.SalesPeriods p) {
        return p.to().plusDays(1).atTime(9, 0).atZone(KST).toInstant();
    }

    /** 5분마다 확인하되 AI는 한 주당 성공 1회, 실패 재시도 포함 최대 3회다. 외부 접수 중 트랜잭션을 열지 않는다. */
    public void runAll(Clock clock) {
        if (!props.aiService().configured()) return;
        Instant deadline = clock.instant().plus(Duration.ofMinutes(20));
        for (Map.Entry<Long, Long> owner : storeService.analysisOwners().entrySet()) {
            if (Thread.currentThread().isInterrupted() || clock.instant().isAfter(deadline)) return;
            try {
                run(owner.getValue(), owner.getKey(), clock.instant());
            } catch (RuntimeException e) {
                log.warn("주간 매출 분석 시작 실패: storeId={}, error={}", owner.getKey(), e.getClass().getSimpleName());
            }
        }
    }

    public void run(Long memberId, Long storeId, Instant now) {
        var p = period(now);
        if (now.isBefore(scheduledFor(p))) return;
        if (jobs.findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(storeId,
                AgentJobType.OPERATIONS_ANALYSIS, p.workflowKey(), Set.of(AgentJobStatus.SUCCEEDED)).isPresent()) return;
        if (eligibility(memberId, storeId, p) != Status.PENDING) return;
        startService.startWeekly(storeId, memberId, p.workflowKey(), p.requestParams(), now);
    }

    /** 완전 수집 여부를 lastSyncedAt이나 판매가 있는 마지막 날짜로 추측하지 않는다. */
    private Status eligibility(Long memberId, Long storeId, AgentAnalysisService.SalesPeriods p) {
        var connections = integrationService.getConnections(storeId, IntegrationProvider.TOSS_PLACE);
        var active = connections.stream().filter(c -> c.status() != IntegrationStatus.DISCONNECTED).toList();
        if (active.isEmpty() || active.stream().anyMatch(c -> c.status() != IntegrationStatus.CONNECTED)) return Status.NOT_CONNECTED;
        if (integrationService.salesCompleteThrough(storeId).filter(day -> !day.isBefore(p.to())).isEmpty()) return Status.WAITING_FOR_DATA;
        var summary = salesSummaryService.getSummary(memberId, storeId, p.from(), p.to(), SalesGroupBy.DAY, null, null);
        if (summary.totals().orderCount() == null || summary.totals().orderCount() == 0) return Status.INSUFFICIENT_DATA;
        return Status.PENDING;
    }

    @Transactional(readOnly = true)
    public AgentWeeklySalesAnalysisResponse view(Long memberId, Long storeId) {
        return view(memberId, storeId, Instant.now());
    }

    @Transactional(readOnly = true)
    public AgentWeeklySalesAnalysisResponse view(Long memberId, Long storeId, Instant now) {
        storeService.checkOwner(memberId, storeId);
        var p = period(now);
        String key = p.workflowKey();
        AgentJob success = jobs.findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(
                storeId, AgentJobType.OPERATIONS_ANALYSIS, key, Set.of(AgentJobStatus.SUCCEEDED)).filter(AgentJob::hasResult).orElse(null);
        AgentJob last = jobs.findFirstByStoreIdAndJobTypeAndWorkflowKeyOrderByIdDesc(storeId, AgentJobType.OPERATIONS_ANALYSIS, key).orElse(null);
        AgentJobResponse job = last == null ? null : AgentJobResponse.from(last, now);
        int attempts = Math.toIntExact(jobs.countByStoreIdAndJobTypeAndWorkflowKey(storeId, AgentJobType.OPERATIONS_ANALYSIS, key));
        Status status;
        if (success != null) status = Status.SUCCESS;
        else if (job != null && Set.of(AgentJobStatus.PENDING, AgentJobStatus.RUNNING, AgentJobStatus.WAITING_AUTH).contains(job.status())) status = Status.RUNNING;
        else if (now.isBefore(scheduledFor(p))) status = Status.SCHEDULED;
        else {
            status = eligibility(memberId, storeId, p);
            if (status == Status.PENDING && job != null) status = Status.FAILED;
        }
        Instant nextRetryAt = status == Status.FAILED && attempts < 3 && job != null && job.finishedAt() != null
                ? job.finishedAt().plus(Duration.ofMinutes(30)) : null;
        AgentJob shown = success != null ? success : jobs.findPreviousWeeklySuccess(storeId, p.from()).orElse(null);
        AgentSalesAnalysisResponse analysis = shown == null ? null : analysisService.weeklyResult(memberId, storeId, shown.getId());
        boolean fallback = shown != null && success == null;
        AgentWeeklySalesAnalysisResponse.Notification notification = null;
        if (analysis != null && analysis.disabledCategories().size() < AgentSalesAnalysisResult.AnalysisCategory.values().length) {
            var result = analysis.result();
            String description = !result.causes().isEmpty() ? result.causes().getFirst().observed()
                    : !result.actions().isEmpty() ? result.actions().getFirst().title() : null;
            if (description != null) notification = new AgentWeeklySalesAnalysisResponse.Notification(
                    "weekly-sales:" + shown.getId(), "주간 매출 분석이 도착했어요", description,
                    "/sales/weekly-analysis?resultJobId=" + shown.getId(), shown.getFinishedAt());
        }
        return new AgentWeeklySalesAnalysisResponse(status, new AgentSalesAnalysisResult.Period(p.from(), p.to()),
                new AgentSalesAnalysisResult.Period(p.compareFrom(), p.compareTo()), scheduledFor(p), attempts,
                nextRetryAt, job, analysis, fallback, notification);
    }
}
