package com.nansogong.service;

import com.nansogong.dto.AgentHomeAnalysisContextResponse;
import com.nansogong.dto.AgentHomeAnalysisResponse;
import com.nansogong.dto.AgentHomeAnalysisResult;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.HomeAnalysisContextResponse;
import com.nansogong.exception.AgentAnalysisException;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.SuggestionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 홈 AI 운영 분석 (OPERATIONS_ANALYSIS, scope HOME, #165). 매출 분석(AgentAnalysisService, #247)과 같은 방식이다:
 * 제안을 만들지 않고 결과를 ai_job.result 에 저장하며, 승인 없이 보여 주기만 한다 (발주 · 쿠폰을 자동 실행하지 않는다).
 * 계약: contracts/home-analysis/, 규칙: docs/rules/domain.md "홈 AI 운영 분석".
 *
 * - 업무 키 home-analysis:{yyyyMMdd} (한국 날짜). 하루에 한 업무다.
 * - 시작: 홈 화면이 진입할 때 부른다. 자동(refresh=false)은 오늘 작업이 하나도 없을 때만 시작한다 (매장당 하루 한 번.
 *   실패해도 다시 자동 시작하지 않는다). 다시 분석(refresh=true)은 진행 중이 아니면 새로 시작한다.
 * - 홈 숫자는 홈 쪽 HomeAnalysisContextService 로만 읽는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentHomeAnalysisService {

    /** request_params.scope 값 */
    static final String SCOPE_HOME = "HOME";
    static final String KEY_PREFIX = "home-analysis:";
    /** 맥락에 붙이는 결정 대기 제안 수 (사장님 제안 목록 순서: 긴급도 → 표시 순서 → 최근) */
    static final int PENDING_SUGGESTION_LIMIT = 20;

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter KEY_DATE = DateTimeFormatter.BASIC_ISO_DATE;   // yyyyMMdd
    private static final Set<AgentJobStatus> ACTIVE = EnumSet.of(AgentJobStatus.PENDING, AgentJobStatus.RUNNING, AgentJobStatus.WAITING_AUTH);
    private static final Set<SuggestionType> LINKABLE = EnumSet.of(SuggestionType.PURCHASE, SuggestionType.COUPON, SuggestionType.MENU);
    private static final Set<SuggestionStatus> WAITING_OWNER = EnumSet.of(SuggestionStatus.PENDING, SuggestionStatus.NEEDS_FIX);
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final StoreService storeService;
    private final AgentJobStartService agentJobStartService;
    private final AgentJobRepository agentJobRepository;
    private final SuggestionRepository suggestionRepository;
    private final HomeAnalysisContextService homeAnalysisContextService;   // 홈 쪽 계약 (domain.md 도메인 사이 메서드 계약)
    private final JsonMapper jsonMapper;

    /** 시작 결과. created 가 false 면 새로 시작하지 않았다 (이미 진행 중 · 오늘 이미 자동 시작함 · 자동 시작 접수 실패) */
    public record Started(AgentHomeAnalysisResponse analysis, boolean created) {}

    /**
     * 홈 분석 시작. 트랜잭션 밖에서 부른다 (AgentJobStartService.start 가 Python 접수를 트랜잭션 밖에서 한다).
     * 자동 시작이 접수에 실패하면(AI 미설정 · 연결 실패) 오류를 내지 않고 실패한 작업(failedJob)이 담긴 조회 결과를 준다:
     * AI 가 없어도 홈은 정상이어야 한다. 다시 분석(refresh)의 접수 실패는 503 · 500 REQUEST_FAILED, 남의 매장은 403 FORBIDDEN
     * ({ code, message }, AgentAnalysisException 으로 바꿔 GlobalExceptionHandler 가 응답한다. PR #308 리뷰).
     * 자동 시작의 "오늘 작업 없음" 확인과 작업 생성은 업무 키 잠금 안에서 한다 (AgentJobStartService.startIfNone):
     * 동시에 들어와 첫 작업이 접수에 실패해도 두 번째 요청이 새 작업을 만들지 않는다.
     */
    public Started start(Long memberId, Long storeId, boolean refresh) {
        try {
            storeService.checkOwner(memberId, storeId);
        } catch (ResponseStatusException e) {
            throw AgentAnalysisException.from(e);
        }
        LocalDate today = today();
        String key = workflowKey(today);
        // 잠금 없이 먼저 본다 (홈 진입마다 잠그지 않게). 최종 확인은 startIfNone 이 잠근 뒤 다시 한다
        if (!refresh && agentJobRepository.existsByStoreIdAndJobTypeAndWorkflowKey(storeId, AgentJobType.OPERATIONS_ANALYSIS, key)) {
            return new Started(view(memberId, storeId), false);
        }
        Map<String, Object> params = requestParams(today);
        boolean created;
        try {
            created = refresh
                    ? agentJobStartService.start(storeId, memberId, AgentJobType.OPERATIONS_ANALYSIS, key, params, params).created()
                    : agentJobStartService.startIfNone(storeId, memberId, AgentJobType.OPERATIONS_ANALYSIS, key, params, params)
                            .map(AgentJobStartService.Started::created).orElse(false);
        } catch (ResponseStatusException e) {
            if (refresh) {
                throw AgentAnalysisException.from(e);
            }
            log.info("홈 분석 자동 시작 접수 실패 ({}): storeId={}", e.getStatusCode(), storeId);
            created = false;
        }
        return new Started(view(memberId, storeId), created);
    }

    /**
     * 화면 조회 (홈 브리핑의 aiAnalysis): 가장 최근 완료 결과 + 오늘 진행 중 · 실패 작업 + 오래됨. 작업을 시작하지 않는다.
     */
    public AgentHomeAnalysisResponse view(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        LocalDate today = today();
        String key = workflowKey(today);
        Instant now = Instant.now();

        AgentJobResponse running = agentJobRepository
                .findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(storeId, AgentJobType.OPERATIONS_ANALYSIS, key, ACTIVE)
                .map(job -> AgentJobResponse.from(job, now))   // 기한이 지났는데 정리 전이면 FAILED · TIMED_OUT 으로 보인다
                .orElse(null);
        AgentJob done = agentJobRepository
                .findFirstByStoreIdAndJobTypeAndWorkflowKeyStartingWithAndStatusInOrderByIdDesc(storeId, AgentJobType.OPERATIONS_ANALYSIS,
                        KEY_PREFIX, EnumSet.of(AgentJobStatus.SUCCEEDED))
                .filter(AgentJob::hasResult)   // 완료(SUCCEEDED)는 결과를 저장해야만 될 수 있다 (AgentJobService.report)
                .orElse(null);

        AgentJobResponse failed;
        if (running != null && running.status() == AgentJobStatus.FAILED) {   // 기한이 지난 진행 중 작업
            failed = running;
            running = null;
        } else {
            failed = agentJobRepository
                    .findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(storeId, AgentJobType.OPERATIONS_ANALYSIS, key,
                            EnumSet.of(AgentJobStatus.FAILED))
                    .filter(job -> done == null || job.getId() > done.getId())
                    .map(AgentJobResponse::from)
                    .orElse(null);
        }
        if (failed != null && running != null && running.jobId() > failed.jobId()) {
            failed = null;   // 실패 뒤 다시 분석 중
        }

        if (done == null) {
            return new AgentHomeAnalysisResponse(today, null, null, null, running, failed, false, null);
        }
        AgentHomeAnalysisResult result = toResult(done.getResult());
        AgentHomeAnalysisResponse.StaleReason staleReason = !today.equals(result.businessDate())
                ? AgentHomeAnalysisResponse.StaleReason.DATE_PASSED
                : dataChanged(memberId, storeId, today, result.dataAsOf()) ? AgentHomeAnalysisResponse.StaleReason.DATA_CHANGED : null;
        return new AgentHomeAnalysisResponse(today, view(storeId, result), done.getId(), done.getFinishedAt(), running, failed,
                staleReason != null, staleReason);
    }

    /**
     * Python 이 읽는 홈 분석 맥락: 작업 행의 매장 · 요청자 · 기준 날짜로 홈 쪽 맥락을 읽고, 이 매장의 결정 대기 제안을 붙인다.
     * 운영 분석 · scope HOME · 진행 중 · 요청자가 있는 작업만 (아니면 409, 없으면 404).
     * 트랜잭션을 열지 않는다 (홈 맥락이 날씨 · 공휴일 외부 호출을 한다).
     * home.dataAsOf 에는 발주 · 쿠폰 · 메뉴 제안(결정 포함)의 마지막 생성 · 변경 시각도 더한다 (#369, Python 이 결과의 dataAsOf 로 그대로 옮긴다).
     * 제안 시각은 제안 목록보다 먼저 읽는다: 읽는 도중 바뀐 제안은 결과가 오래된 쪽으로 보이게 한다.
     */
    public AgentHomeAnalysisContextResponse context(Long jobId) {
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow(AgentAnalysisException::jobNotFound);
        requireHomeJob(job);
        requireActive(job);
        if (job.getRequestedByMemberId() == null) {
            throw AgentAnalysisException.conflict("요청한 사장님이 없는 작업입니다");
        }
        Instant suggestionsChangedAt = suggestionsChangedAt(job.getStoreId());
        HomeAnalysisContextResponse home = withDataAsOf(homeAnalysisContextService.context(job.getRequestedByMemberId(),
                job.getStoreId(), businessDate(job)), suggestionsChangedAt);
        List<AgentHomeAnalysisContextResponse.PendingSuggestion> pending = suggestionRepository
                .findForOwner(job.getStoreId(), LINKABLE, WAITING_OWNER, MenuImproveCheckService.WORKFLOW_KEY_PREFIX,
                        PageRequest.of(0, PENDING_SUGGESTION_LIMIT))
                .map(s -> new AgentHomeAnalysisContextResponse.PendingSuggestion(s.getId(), s.getSuggestionType(), s.getStatus(),
                        s.getTitle(), s.getSummary(), s.getBusinessDate()))
                .getContent();
        return new AgentHomeAnalysisContextResponse(home, pending);
    }

    /**
     * Python 이 분석 결과를 저장한다. 작업 행을 잠근 뒤 확인한다 (매출 분석 saveResult 와 같은 순서).
     * - 운영 분석 · scope HOME 이 아니면 409
     * - 이미 결과가 있으면 새로 저장하지 않고 처음 결과를 돌려준다 (응답 유실 후 재시도)
     * - 진행 중이 아니면 409
     * - 기준 날짜가 작업과 다르면 400
     * - tasks: PURCHASE · COUPON · MENU 만 suggestionId 를 넣을 수 있고 이 매장 · 같은 유형이어야 한다 (400)
     * - conflicts: 제안은 이 매장의 발주 · 쿠폰 · 메뉴 제안이어야 하고, 자기 자신과 충돌할 수 없다 (400)
     * - 제안의 상태는 보지 않는다 (분석 도중 사장님이 결정할 수 있다. 지금 상태는 조회가 준다)
     */
    @Transactional
    public AgentHomeAnalysisResult saveResult(Long jobId, AgentHomeAnalysisResult result) {
        AgentJob job = agentJobRepository.findByIdForUpdate(jobId).orElseThrow(AgentAnalysisException::jobNotFound);
        requireHomeJob(job);
        if (job.hasResult()) {
            return toResult(job.getResult());
        }
        requireActive(job);
        if (!businessDate(job).equals(result.businessDate())) {
            throw AgentAnalysisException.invalid("결과의 기준 날짜가 작업과 다릅니다");
        }
        Long storeId = job.getStoreId();
        for (AgentHomeAnalysisResult.Task task : result.tasks()) {
            if (task.suggestionId() == null) {
                continue;
            }
            SuggestionType expected = suggestionTypeOf(task.type());
            if (expected == null) {
                throw AgentAnalysisException.invalid(task.type() + " 할 일은 suggestionId 를 넣지 않습니다");
            }
            requireLinkable(storeId, task.suggestionId(), EnumSet.of(expected));
        }
        for (AgentHomeAnalysisResult.Conflict conflict : result.conflicts()) {
            requireLinkable(storeId, conflict.suggestionId(), LINKABLE);
            if (conflict.relatedSuggestionId() != null) {
                if (conflict.relatedSuggestionId().equals(conflict.suggestionId())) {
                    throw AgentAnalysisException.invalid("제안이 자기 자신과 충돌할 수 없습니다: " + conflict.suggestionId());
                }
                requireLinkable(storeId, conflict.relatedSuggestionId(), LINKABLE);
            }
        }
        job.saveResult(jsonMapper.convertValue(result, MAP));
        return result;
    }

    // ---- 도우미 ----

    /** 업무 키 home-analysis:{yyyyMMdd} (22자, db.md 64자 이내) */
    static String workflowKey(LocalDate businessDate) {
        return KEY_PREFIX + businessDate.format(KEY_DATE);
    }

    /** request_params = Python 작업 입력: { scope: HOME, businessDate: yyyy-MM-dd } */
    static Map<String, Object> requestParams(LocalDate businessDate) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("scope", SCOPE_HOME);
        params.put("businessDate", businessDate.toString());
        return params;
    }

    /** PURCHASE · COUPON · MENU → 가리킬 수 있는 제안 유형. 나머지는 가리킬 제안이 없다 */
    static SuggestionType suggestionTypeOf(AgentHomeAnalysisResult.TaskType type) {
        return switch (type) {
            case PURCHASE -> SuggestionType.PURCHASE;
            case COUPON -> SuggestionType.COUPON;
            case MENU -> SuggestionType.MENU;
            case RECEIVING, INVENTORY, REVIEW -> null;
        };
    }

    private static LocalDate today() {
        return LocalDate.now(SEOUL);
    }

    /** 지금 자료 기준 시각 = 홈 쪽 dataAsOf 와 발주 · 쿠폰 · 메뉴 제안(결정 포함)의 마지막 생성 · 변경 시각 중 늦은 값 (맥락의 home.dataAsOf 와 같은 기준) */
    private boolean dataChanged(Long memberId, Long storeId, LocalDate today, OffsetDateTime resultAsOf) {
        OffsetDateTime home = homeAnalysisContextService.dataAsOf(memberId, storeId, today);
        Instant now = latest(home == null ? null : home.toInstant(), suggestionsChangedAt(storeId));
        return now != null && resultAsOf != null && now.isAfter(resultAsOf.toInstant());
    }

    /**
     * 이 매장 발주 · 쿠폰 · 메뉴 제안의 마지막 생성 · 변경 시각 (#369). 없으면 null.
     * 새 제안 · 새 버전 · 보완 필요 · 결정(승인 · 보류 · 반려)을 모두 잡는다. 상태로 거르지 않는다:
     * 거르면 분석 뒤 생긴 제안이 결정돼 대기에서 빠질 때 최댓값이 과거로 돌아가 오래됨이 풀린다 (PR #426 리뷰).
     */
    private Instant suggestionsChangedAt(Long storeId) {
        return suggestionRepository.findLastChangedAt(storeId, LINKABLE, MenuImproveCheckService.WORKFLOW_KEY_PREFIX);
    }

    /** 홈 맥락의 dataAsOf 를 제안 시각과 비교해 늦은 값으로 (홈 쪽 응답의 다른 칸은 그대로) */
    private static HomeAnalysisContextResponse withDataAsOf(HomeAnalysisContextResponse home, Instant suggestionsChangedAt) {
        if (suggestionsChangedAt == null || !suggestionsChangedAt.isAfter(home.dataAsOf().toInstant())) {
            return home;
        }
        return new HomeAnalysisContextResponse(home.businessDate(), home.timezone(), suggestionsChangedAt.atZone(SEOUL).toOffsetDateTime(),
                home.sales(), home.inventory(), home.receiving(), home.weather(), home.upcomingHolidays(), home.missing());
    }

    private static Instant latest(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }

    private static void requireHomeJob(AgentJob job) {
        if (job.getJobType() != AgentJobType.OPERATIONS_ANALYSIS) {
            throw AgentAnalysisException.conflict("운영 분석 작업이 아닙니다: " + job.getJobType());
        }
        if (!SCOPE_HOME.equals(job.getRequestParams() == null ? null : job.getRequestParams().get("scope"))) {
            throw AgentAnalysisException.conflict("홈 분석 작업이 아닙니다");
        }
    }

    private static void requireActive(AgentJob job) {
        if (!job.isActive()) {
            throw AgentAnalysisException.conflict("이미 끝난 작업입니다: " + job.getStatus());
        }
    }

    /** 작업 행의 request_params 에서 기준 날짜를 읽는다 (Spring 이 시작할 때 넣은 값) */
    private static LocalDate businessDate(AgentJob job) {
        try {
            return LocalDate.parse(Objects.toString(job.getRequestParams().get("businessDate")));
        } catch (RuntimeException e) {
            throw AgentAnalysisException.conflict("작업 입력의 기준 날짜가 올바르지 않습니다");
        }
    }

    private void requireLinkable(Long storeId, Long suggestionId, Set<SuggestionType> types) {
        boolean linkable = suggestionRepository.findById(suggestionId)
                .filter(s -> s.getStoreId().equals(storeId) && types.contains(s.getSuggestionType()))
                .isPresent();
        if (!linkable) {
            throw AgentAnalysisException.invalid("이 매장의 " + types + " 제안이 아닙니다: " + suggestionId);
        }
    }

    private AgentHomeAnalysisResponse.Result view(Long storeId, AgentHomeAnalysisResult result) {
        List<Long> ids = Stream.concat(result.tasks().stream().map(AgentHomeAnalysisResult.Task::suggestionId),
                        result.conflicts().stream().flatMap(c -> Stream.of(c.suggestionId(), c.relatedSuggestionId())))
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, SuggestionStatus> statuses = suggestionRepository.findAllById(ids).stream()
                .filter(s -> s.getStoreId().equals(storeId))
                .collect(Collectors.toMap(Suggestion::getId, Suggestion::getStatus));
        List<AgentHomeAnalysisResponse.Task> tasks = result.tasks().stream()
                .sorted(Comparator.comparing(AgentHomeAnalysisResult.Task::urgency))   // URGENT 먼저, 같은 긴급도는 저장 순서 (안정 정렬)
                .map(t -> new AgentHomeAnalysisResponse.Task(t.type(), t.urgency(), t.title(), t.reason(), t.suggestionId(),
                        t.suggestionId() == null ? null : statuses.get(t.suggestionId())))
                .toList();
        List<AgentHomeAnalysisResponse.Conflict> conflicts = result.conflicts().stream()
                .map(c -> new AgentHomeAnalysisResponse.Conflict(c.kind(), c.suggestionId(), statuses.get(c.suggestionId()),
                        c.relatedSuggestionId(), c.relatedSuggestionId() == null ? null : statuses.get(c.relatedSuggestionId()),
                        c.reason()))
                .toList();
        return new AgentHomeAnalysisResponse.Result(result.dataAsOf(), result.businessDate(), result.summary(), tasks, conflicts,
                result.missing());
    }

    private AgentHomeAnalysisResult toResult(Map<String, Object> stored) {
        return jsonMapper.convertValue(stored, AgentHomeAnalysisResult.class);
    }
}
