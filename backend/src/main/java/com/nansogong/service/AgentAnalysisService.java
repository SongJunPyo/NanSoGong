package com.nansogong.service;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSalesAnalysisResponse;
import com.nansogong.dto.AgentSalesAnalysisContextResponse;
import com.nansogong.dto.AgentSalesAnalysisResult;
import com.nansogong.dto.SalesAnalysisContextResponse;
import com.nansogong.dto.AgentSalesAnalysisStartRequest;
import com.nansogong.dto.AgentSalesAnalysisStage;
import com.nansogong.exception.AgentAnalysisException;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentAnalysisMode;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.SuggestionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 운영 분석 작업 (OPERATIONS_ANALYSIS, #247). 작업 하나에 request_params.scope 로 업무를 나눈다: 매출 분석 SALES (홈 HOME 은 #165).
 * 제안을 만들지 않고 결과를 ai_job.result 에 저장한다. 결과는 승인 없이 보여 주기만 한다 (발주 · 쿠폰을 자동 실행하지 않는다).
 * 계약: contracts/sales-analysis/, 규칙: docs/rules/domain.md "운영 분석".
 *
 * 매출 · 비용 숫자는 매출 쪽 SalesAnalysisContextService 로만 읽는다: 맥락(context)과 오래됨 판단용 자료 기준 시각(dataAsOf).
 */
@Service
@RequiredArgsConstructor
public class AgentAnalysisService {

    /** request_params.scope 값 */
    static final String SCOPE_SALES = "SALES";
    /** 한 번에 분석할 수 있는 최대 일수 (매출 보기와 같음) */
    static final int MAX_DAYS = 366;
    /** "오늘"을 정하는 시간대 (판매의 영업일과 같은 한국 날짜) */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    private static final DateTimeFormatter KEY_DATE = DateTimeFormatter.BASIC_ISO_DATE;   // yyyyMMdd
    private static final Set<AgentJobStatus> ACTIVE = EnumSet.of(AgentJobStatus.PENDING, AgentJobStatus.RUNNING, AgentJobStatus.WAITING_AUTH);
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final StoreService storeService;
    private final AgentJobStartService agentJobStartService;
    private final AgentJobRepository agentJobRepository;
    private final SuggestionRepository suggestionRepository;
    private final SalesAnalysisContextService salesAnalysisContextService;   // 매출 쪽 계약 (domain.md 도메인 사이 메서드 계약)
    private final AgentAnalysisSettingService agentAnalysisSettingService;
    private final JsonMapper jsonMapper;

    /** 맥락에 붙이는 검토 대기 제안 수 (사장님 제안 목록 순서: 긴급도 → 표시 순서 → 최근) */
    static final int PENDING_SUGGESTION_LIMIT = 20;
    private static final Set<SuggestionType> ACTION_TYPES = EnumSet.of(SuggestionType.PURCHASE, SuggestionType.COUPON, SuggestionType.MENU);

    /**
     * 매출 분석 시작. 같은 기간 · 비교 기간이 진행 중이면 그 작업을 돌려준다 (created = false).
     * 트랜잭션 밖에서 부른다 (AgentJobStartService.start 가 Python 접수를 트랜잭션 밖에서 한다).
     */
    public AgentJobStartService.Started startSales(Long memberId, Long storeId, AgentSalesAnalysisStartRequest request) {
        storeService.checkOwner(memberId, storeId);
        SalesPeriods periods = SalesPeriods.of(request.from(), request.to(), request.compareFrom(), request.compareTo())
                .requireEnded(LocalDate.now(BUSINESS_ZONE));
        SalesWorkflow workflow = SalesWorkflow.of(request.stage(), request.actionTypes(), request.diagnosisJobId());
        requireDiagnosis(memberId, storeId, periods, workflow);
        Map<String, Object> params = periods.requestParams();
        workflow.addParams(params);
        return agentJobStartService.start(storeId, memberId, AgentJobType.OPERATIONS_ANALYSIS, workflow.key(periods), params, params);
    }

    /**
     * Python 이 분석 결과를 저장한다. 작업 행을 잠근 뒤 확인한다.
     * - 운영 분석 작업 · scope SALES 가 아니면 409 (결과가 있어도 먼저 본다: 다른 scope 결과를 매출 모양으로 읽지 않게)
     * - 이미 결과가 있으면 새로 저장하지 않고 처음 결과를 돌려준다 (응답 유실 후 재시도. 끝난 작업이어도 같다)
     * - 진행 중이 아니면 409
     * - 기간 · 비교 기간이 작업과 다르면 400
     * - 운영 제안: REVIEW 는 suggestionId 없이, 나머지는 있으면 이 매장 · 같은 유형의 제안이어야 한다 (400). 상태는 보지 않는다
     *   (분석 도중 사장님이 승인하면 저장이 거절되기 때문. 지금 상태는 조회 API 가 준다)
     */
    @Transactional
    public AgentSalesAnalysisResult saveResult(Long jobId, AgentSalesAnalysisResult result) {
        AgentJob job = agentJobRepository.findByIdForUpdate(jobId)
                .orElseThrow(AgentAnalysisException::jobNotFound);
        requireSalesJob(job);
        if (job.hasResult()) {
            return toResult(job.getResult());
        }
        requireActive(job);

        SalesPeriods periods = SalesPeriods.from(job.getRequestParams());
        AgentSalesAnalysisResult.Period expectedCompare = periods.compareFrom() == null ? null
                : new AgentSalesAnalysisResult.Period(periods.compareFrom(), periods.compareTo());
        if (!new AgentSalesAnalysisResult.Period(periods.from(), periods.to()).equals(result.period())
                || !Objects.equals(expectedCompare, result.comparePeriod())) {
            throw AgentAnalysisException.invalid("결과의 기간 · 비교 기간이 작업과 다릅니다");
        }
        SalesWorkflow workflow = SalesWorkflow.from(job.getRequestParams());
        requireDiagnosis(job.getRequestedByMemberId(), job.getStoreId(), periods, workflow);
        if (workflow.stage() == AgentSalesAnalysisStage.DIAGNOSIS && (result.causes().size() > 3 || !result.actions().isEmpty())) {
            throw AgentAnalysisException.invalid("원인 진단은 원인 세 개 이하만 저장합니다");
        }
        if (workflow.stage() == AgentSalesAnalysisStage.ACTIONS && (!result.causes().isEmpty() || result.actions().stream()
                .anyMatch(a -> a.type() != AgentSalesAnalysisResult.ActionType.REVIEW && !workflow.actionTypes().contains(a.type())))) {
            throw AgentAnalysisException.invalid("선택한 주제의 운영 제안만 저장할 수 있습니다");
        }
        checkActions(job.getStoreId(), result.actions());

        job.saveResult(jsonMapper.convertValue(result, MAP));
        return result;
    }

    /** 화면의 매출 분석 결과 조회: 같은 업무 키의 가장 최근 완료 결과 + 진행 중 작업 */
    @Transactional(readOnly = true)
    public AgentSalesAnalysisResponse salesResult(Long memberId, Long storeId, LocalDate from, LocalDate to,
                                                  LocalDate compareFrom, LocalDate compareTo) {
        return salesResult(memberId, storeId, from, to, compareFrom, compareTo, null, null, null);
    }

    @Transactional(readOnly = true)
    public AgentSalesAnalysisResponse salesResult(Long memberId, Long storeId, LocalDate from, LocalDate to,
                                                  LocalDate compareFrom, LocalDate compareTo, AgentSalesAnalysisStage stage,
                                                  List<AgentSalesAnalysisResult.ActionType> actionTypes, Long diagnosisJobId) {
        storeService.checkOwner(memberId, storeId);
        SalesPeriods periods = SalesPeriods.of(from, to, compareFrom, compareTo).requireEnded(LocalDate.now(BUSINESS_ZONE));
        SalesWorkflow workflow = SalesWorkflow.of(stage, actionTypes, diagnosisJobId);
        requireDiagnosis(memberId, storeId, periods, workflow);
        String key = workflow.key(periods);
        Set<AgentSalesAnalysisResult.AnalysisCategory> disabled = agentAnalysisSettingService.disabledCategories(memberId, storeId);
        AgentJobResponse running = agentJobRepository
                .findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(storeId, AgentJobType.OPERATIONS_ANALYSIS, key, ACTIVE)
                .map(job -> AgentJobResponse.from(job, Instant.now()))   // 기한이 지났는데 정리 전이면 FAILED · TIMED_OUT 으로 보인다
                .orElse(null);
        // 완료(SUCCEEDED)는 결과를 저장해야만 될 수 있다 (AgentJobService.report)
        return agentJobRepository
                .findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(storeId, AgentJobType.OPERATIONS_ANALYSIS, key,
                        EnumSet.of(AgentJobStatus.SUCCEEDED))
                .filter(AgentJob::hasResult)
                .map(done -> {
                    AgentSalesAnalysisResult result = toResult(done.getResult());
                    return new AgentSalesAnalysisResponse(view(storeId, result, disabled, agentAnalysisSettingService.mode(memberId, storeId)), done.getId(), done.getFinishedAt(), running,
                            stale(storeId, periods, result.dataAsOf()), List.copyOf(disabled));
                })
                .orElseGet(() -> new AgentSalesAnalysisResponse(null, null, null, running, false, List.copyOf(disabled)));
    }

    /** 결과를 만든 뒤 매출 · 비용 자료가 바뀌었는지. 자료가 하나도 없으면(dataAsOf null) 오래되지 않은 것으로 본다 (#281) */
    private boolean stale(Long storeId, SalesPeriods p, OffsetDateTime resultAsOf) {
        OffsetDateTime now = salesAnalysisContextService.dataAsOf(storeId, p.from(), p.to(), p.compareFrom(), p.compareTo());
        return now != null && resultAsOf != null && now.toInstant().isAfter(resultAsOf.toInstant());
    }

    /** 주간 조회용 저장 결과. 외부 번호만으로 다른 매장·단계 결과를 읽지 못한다. */
    @Transactional(readOnly = true)
    public AgentSalesAnalysisResponse weeklyResult(Long memberId, Long storeId, Long jobId) {
        storeService.checkOwner(memberId, storeId);
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow(AgentAnalysisException::jobNotFound);
        requireSalesJob(job);
        if (!job.getStoreId().equals(storeId) || job.getStatus() != AgentJobStatus.SUCCEEDED || !job.hasResult()
                || SalesWorkflow.from(job.getRequestParams()).stage() != AgentSalesAnalysisStage.COMBINED) {
            throw AgentAnalysisException.conflict("완료된 이 매장의 주간 결과만 조회할 수 있습니다");
        }
        Set<AgentSalesAnalysisResult.AnalysisCategory> disabled = agentAnalysisSettingService.disabledCategories(memberId, storeId);
        AgentSalesAnalysisResult result = toResult(job.getResult());
        return new AgentSalesAnalysisResponse(view(storeId, result, disabled, agentAnalysisSettingService.mode(memberId, storeId)),
                job.getId(), job.getFinishedAt(), null, stale(storeId, SalesPeriods.from(job.getRequestParams()), result.dataAsOf()),
                List.copyOf(disabled));
    }

    /**
     * Python 이 읽는 매출 분석 맥락 (#247): 작업 행의 매장 · 요청자 · 기간으로 매출 쪽 맥락을 읽고, 이 매장의 검토 대기 제안을 붙인다.
     * 운영 분석 · scope SALES · 진행 중 · 요청자가 있는 작업만 (아니면 409, 없으면 404)
     * 격리 수준은 매출 쪽 context 와 같게 둔다: 안쪽 트랜잭션이 여기에 합류하면 안쪽 격리 수준은 무시되므로,
     * 숫자와 dataAsOf 를 한 스냅숏에서 읽게 바깥에서 REPEATABLE_READ 를 연다 (아니면 그 사이 저장된 판매로 stale 이 켜지지 않는다)
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AgentSalesAnalysisContextResponse salesContext(Long jobId, int workflowVersion) {
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow(AgentAnalysisException::jobNotFound);
        requireSalesJob(job);
        requireActive(job);
        if (job.getRequestedByMemberId() == null) {
            throw AgentAnalysisException.conflict("요청한 사장님이 없는 작업입니다");   // 매출 분석은 사장님이 화면에서 시작한다
        }
        SalesWorkflow workflow = SalesWorkflow.from(job.getRequestParams());
        if (workflow.stage() != AgentSalesAnalysisStage.COMBINED && workflowVersion != 1) {
            // 이전 워커는 추가 입력을 무시하므로, 유료 생성에 필요한 맥락을 읽기 전에 거절한다.
            throw AgentAnalysisException.conflict("단계별 매출 진단을 지원하는 워커가 필요합니다");
        }
        SalesPeriods p = SalesPeriods.from(job.getRequestParams());
        SalesAnalysisContextResponse sales = salesAnalysisContextService.context(job.getRequestedByMemberId(), job.getStoreId(),
                p.from(), p.to(), p.compareFrom(), p.compareTo());
        List<AgentSalesAnalysisContextResponse.PendingSuggestion> pending = suggestionRepository
                .findForOwner(job.getStoreId(), ACTION_TYPES, EnumSet.of(SuggestionStatus.PENDING), MenuImproveCheckService.WORKFLOW_KEY_PREFIX,
                        PageRequest.of(0, PENDING_SUGGESTION_LIMIT))
                .map(s -> new AgentSalesAnalysisContextResponse.PendingSuggestion(s.getId(), s.getSuggestionType(), s.getTitle(),
                        s.getSummary(), s.getBusinessDate()))
                .getContent();
        AgentSalesAnalysisResult diagnosis = requireDiagnosis(job.getRequestedByMemberId(), job.getStoreId(), p, workflow);
        return new AgentSalesAnalysisContextResponse(sales, pending,
                new AgentSalesAnalysisContextResponse.Workflow(workflow.stage(), workflow.actionTypes(), workflow.diagnosisJobId(),
                        diagnosis == null ? List.of() : diagnosis.causes()));
    }

    /** 제안은 같은 사장님·매장·기간의 완료된 원인 진단에만 연결한다. */
    private AgentSalesAnalysisResult requireDiagnosis(Long memberId, Long storeId, SalesPeriods periods, SalesWorkflow workflow) {
        if (workflow.stage() != AgentSalesAnalysisStage.ACTIONS) return null;
        AgentJob parent = agentJobRepository.findById(workflow.diagnosisJobId())
                .filter(j -> j.getStoreId().equals(storeId) && Objects.equals(j.getRequestedByMemberId(), memberId)
                        && j.getJobType() == AgentJobType.OPERATIONS_ANALYSIS && j.getStatus() == AgentJobStatus.SUCCEEDED && j.hasResult())
                .orElseThrow(() -> AgentAnalysisException.invalid("완료된 원인 진단을 확인할 수 없습니다"));
        requireSalesJob(parent);
        if (!SalesPeriods.from(parent.getRequestParams()).equals(periods)
                || SalesWorkflow.from(parent.getRequestParams()).stage() != AgentSalesAnalysisStage.DIAGNOSIS) {
            throw AgentAnalysisException.invalid("이 분석 기간의 원인 진단이 아닙니다");
        }
        return toResult(parent.getResult());
    }

    record SalesWorkflow(AgentSalesAnalysisStage stage, List<AgentSalesAnalysisResult.ActionType> actionTypes, Long diagnosisJobId) {
        static SalesWorkflow of(AgentSalesAnalysisStage stage, List<AgentSalesAnalysisResult.ActionType> types, Long parent) {
            AgentSalesAnalysisStage actual = stage == null ? AgentSalesAnalysisStage.COMBINED : stage;
            EnumSet<AgentSalesAnalysisResult.ActionType> selected = EnumSet.noneOf(AgentSalesAnalysisResult.ActionType.class);
            if (types != null) {
                if (types.size() > 3 || types.stream().anyMatch(t -> t == null || t == AgentSalesAnalysisResult.ActionType.REVIEW)) {
                    throw AgentAnalysisException.invalid("제안 주제는 발주·프로모션·메뉴 중에서 선택해 주세요");
                }
                selected.addAll(types);
            }
            if (actual == AgentSalesAnalysisStage.ACTIONS) {
                if (selected.isEmpty() || parent == null || parent <= 0) {
                    throw AgentAnalysisException.invalid("원인 진단과 보고 싶은 제안 주제를 선택해 주세요");
                }
            } else if (!selected.isEmpty() || parent != null) {
                throw AgentAnalysisException.invalid("운영 제안 단계에서만 주제와 원인 진단을 지정할 수 있습니다");
            }
            return new SalesWorkflow(actual, List.copyOf(selected), parent);
        }

        static SalesWorkflow from(Map<String, Object> params) {
            try {
                AgentSalesAnalysisStage stage = params.get("stage") == null ? null : AgentSalesAnalysisStage.valueOf(params.get("stage").toString());
                List<AgentSalesAnalysisResult.ActionType> types = params.get("actionTypes") instanceof List<?> values
                        ? values.stream().map(v -> AgentSalesAnalysisResult.ActionType.valueOf(v.toString())).toList() : List.of();
                Long parent = params.get("diagnosisJobId") == null ? null : Long.valueOf(params.get("diagnosisJobId").toString());
                return of(stage, types, parent);
            } catch (RuntimeException exception) {
                throw AgentAnalysisException.conflict("분석 작업의 단계·주제 정보가 올바르지 않습니다");
            }
        }

        String key(SalesPeriods periods) {
            if (stage == AgentSalesAnalysisStage.COMBINED) return periods.workflowKey();
            if (stage == AgentSalesAnalysisStage.DIAGNOSIS) return periods.workflowKey() + ":d";
            // 기준 진단 버전과 정규화된 주제가 같으면 같은 업무다. 최댓값도 64자 이하다.
            return "sales-actions:" + diagnosisJobId + ":" + actionTypes.stream().map(t -> t.name().substring(0, 1)).collect(Collectors.joining());
        }

        void addParams(Map<String, Object> params) {
            if (stage == AgentSalesAnalysisStage.COMBINED) return;
            params.put("stage", stage.name());
            if (stage == AgentSalesAnalysisStage.ACTIONS) {
                params.put("actionTypes", actionTypes.stream().map(Enum::name).toList());
                params.put("diagnosisJobId", diagnosisJobId);
            }
        }
    }

    private void requireSalesJob(AgentJob job) {
        if (job.getJobType() != AgentJobType.OPERATIONS_ANALYSIS) {
            throw AgentAnalysisException.conflict("운영 분석 작업이 아닙니다: " + job.getJobType());
        }
        if (!SCOPE_SALES.equals(job.getRequestParams() == null ? null : job.getRequestParams().get("scope"))) {
            throw AgentAnalysisException.conflict("매출 분석 작업이 아닙니다");
        }
    }

    private static void requireActive(AgentJob job) {
        if (!job.isActive()) {
            throw AgentAnalysisException.conflict("이미 끝난 작업입니다: " + job.getStatus());
        }
    }

    private void checkActions(Long storeId, List<AgentSalesAnalysisResult.Action> actions) {
        for (AgentSalesAnalysisResult.Action action : actions) {
            if (action.suggestionId() == null) {
                continue;
            }
            SuggestionType expected = suggestionTypeOf(action.type());
            if (expected == null) {
                throw AgentAnalysisException.invalid("자료 확인(REVIEW) 제안은 suggestionId 를 넣지 않습니다");
            }
            boolean linkable = suggestionRepository.findById(action.suggestionId())
                    .filter(s -> s.getStoreId().equals(storeId) && s.getSuggestionType() == expected)
                    .isPresent();
            if (!linkable) {
                throw AgentAnalysisException.invalid("이 매장의 " + expected + " 제안이 아닙니다: " + action.suggestionId());
            }
        }
    }

    /** 운영 제안 종류 → 가리킬 수 있는 제안 유형. REVIEW 는 가리킬 제안이 없다 */
    static SuggestionType suggestionTypeOf(AgentSalesAnalysisResult.ActionType type) {
        return switch (type) {
            case PURCHASE -> SuggestionType.PURCHASE;
            case COUPON -> SuggestionType.COUPON;
            case MENU -> SuggestionType.MENU;
            case REVIEW -> null;
        };
    }

    /**
     * 화면에 줄 결과. 회원이 꺼 둔 분류(#304)의 원인 · 제안은 뺀다. category 가 없는(#304 전에 저장된) 항목은 끌 수 없어 남긴다.
     * missing 은 분류가 없어 거르지 않는다
     */
    private AgentSalesAnalysisResponse.Result view(Long storeId, AgentSalesAnalysisResult result,
                                                   Set<AgentSalesAnalysisResult.AnalysisCategory> disabled, AgentAnalysisMode mode) {
        Comparator<AgentSalesAnalysisResult.AnalysisCategory> order = Comparator.comparingInt(
                category -> mode == AgentAnalysisMode.SALES_FOCUSED
                        && category == AgentSalesAnalysisResult.AnalysisCategory.SALES_TREND ? 0 : 1);
        List<AgentSalesAnalysisResult.Action> shown = result.actions().stream().filter(a -> shown(a.category(), disabled))
                .sorted(Comparator.comparing(AgentSalesAnalysisResult.Action::category, order)).toList();
        List<Long> ids = shown.stream().map(AgentSalesAnalysisResult.Action::suggestionId).filter(Objects::nonNull).toList();
        Map<Long, SuggestionStatus> statuses = suggestionRepository.findAllById(ids).stream()
                .filter(s -> s.getStoreId().equals(storeId))
                .collect(Collectors.toMap(Suggestion::getId, Suggestion::getStatus));
        List<AgentSalesAnalysisResponse.Action> actions = shown.stream()
                .map(a -> new AgentSalesAnalysisResponse.Action(a.type(), a.title(), a.reason(), a.suggestionId(),
                        a.suggestionId() == null ? null : statuses.get(a.suggestionId()), a.category()))
                .toList();
        List<AgentSalesAnalysisResult.Cause> causes = result.causes().stream().filter(c -> shown(c.category(), disabled))
                .sorted(Comparator.comparing(AgentSalesAnalysisResult.Cause::category, order)).toList();
        return new AgentSalesAnalysisResponse.Result(result.dataAsOf(), result.period(), result.comparePeriod(),
                causes, actions, result.missing());
    }

    private static boolean shown(AgentSalesAnalysisResult.AnalysisCategory category, Set<AgentSalesAnalysisResult.AnalysisCategory> disabled) {
        return category == null || !disabled.contains(category);
    }

    private AgentSalesAnalysisResult toResult(Map<String, Object> stored) {
        return jsonMapper.convertValue(stored, AgentSalesAnalysisResult.class);
    }

    /**
     * 매출 분석 기간 · 비교 기간. 규칙은 매출 보기와 같다: 시작 ≤ 끝, 양 끝 포함 최대 366일, 비교 기간은 둘 다 지정하거나 둘 다 생략.
     * 업무 키: sales-analysis:{from}-{to}:{compareFrom}-{compareTo} (yyyyMMdd, 비교 기간이 없으면 :none). 최대 50자 (db.md 64자 이내)
     */
    record SalesPeriods(LocalDate from, LocalDate to, LocalDate compareFrom, LocalDate compareTo) {

        static SalesPeriods of(LocalDate from, LocalDate to, LocalDate compareFrom, LocalDate compareTo) {
            if (from == null || to == null) {
                throw AgentAnalysisException.invalid("분석 기간(from · to)을 넣어 주세요");
            }
            check(from, to, "분석");
            if ((compareFrom == null) != (compareTo == null)) {
                throw AgentAnalysisException.invalid("비교 기간은 compareFrom · compareTo 를 함께 넣거나 함께 빼 주세요");
            }
            if (compareFrom != null) {
                check(compareFrom, compareTo, "비교");
            }
            return new SalesPeriods(from, to, compareFrom, compareTo);
        }

        /** 작업 행의 request_params 에서 다시 읽는다 (Spring 이 시작할 때 넣은 값) */
        static SalesPeriods from(Map<String, Object> params) {
            try {
                return of(date(params, "from"), date(params, "to"), date(params, "compareFrom"), date(params, "compareTo"));
            } catch (RuntimeException e) {   // 시작 때 검사한 값이라 여기서 틀리면 작업 행이 잘못된 것
                throw AgentAnalysisException.conflict("작업 입력의 기간이 올바르지 않습니다");
            }
        }

        /**
         * 분석 기간 · 비교 기간은 어제(한국 날짜)까지만이다 (#215). 오늘은 판매가 아직 다 들어오지 않아 매출이 줄어든 것처럼 보인다.
         * 시작 · 조회에서만 본다. 작업 입력에서 다시 읽을 때(from)는 보지 않는다 (시작한 날이 지나면 늘 어제 이전이다)
         */
        SalesPeriods requireEnded(LocalDate today) {
            LocalDate last = compareTo != null && compareTo.isAfter(to) ? compareTo : to;
            if (!last.isBefore(today)) {
                throw AgentAnalysisException.invalid("분석 기간 · 비교 기간은 어제(" + today.minusDays(1) + ")까지만 넣을 수 있습니다");
            }
            return this;
        }

        String workflowKey() {
            String compare = compareFrom == null ? "none" : compareFrom.format(KEY_DATE) + "-" + compareTo.format(KEY_DATE);
            return "sales-analysis:" + from.format(KEY_DATE) + "-" + to.format(KEY_DATE) + ":" + compare;
        }

        /** request_params = Python 작업 입력: { scope, from, to, compareFrom, compareTo } (날짜는 yyyy-MM-dd, 비교 기간이 없으면 null) */
        Map<String, Object> requestParams() {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("scope", SCOPE_SALES);
            params.put("from", from.toString());
            params.put("to", to.toString());
            params.put("compareFrom", compareFrom == null ? null : compareFrom.toString());
            params.put("compareTo", compareTo == null ? null : compareTo.toString());
            return params;
        }

        private static void check(LocalDate from, LocalDate to, String what) {
            if (from.isAfter(to)) {
                throw AgentAnalysisException.invalid(what + " 시작일이 종료일보다 늦습니다");
            }
            if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
                throw AgentAnalysisException.invalid(what + " 기간은 " + MAX_DAYS + "일까지입니다");
            }
        }

        private static LocalDate date(Map<String, Object> params, String name) {
            Object value = params.get(name);
            return value == null ? null : LocalDate.parse(value.toString());
        }
    }
}
