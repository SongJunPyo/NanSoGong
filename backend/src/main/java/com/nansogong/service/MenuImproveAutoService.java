package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.MenuImproveTargetResponse;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.MenuType;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.MenuRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 메뉴 개선 추천 정기 자동 생성 (#193). 사장님이 요청하지 않아도 서버가 매일 새벽 만든다 (화면에는 요청 버튼이 없다).
 * <ul>
 *   <li>매장마다 개선 후보({@link MenuImproveTargetService#candidatesOf})를 후보 순서대로 보고, 새로 추천할 메뉴만 매장당 {@value #MAX_PER_STORE}개까지 작업을 시작한다</li>
 *   <li>새로 추천할 메뉴 = 받은 추천이 없거나, 마지막 추천 때와 원가 · 목표 원가율이 다른 메뉴. 같은 상황이면 다시 만들지 않는다 (AI 비용 · 사장님 부담)</li>
 *   <li>같은 메뉴의 작업이 진행 중이면 새로 만들지 않는다 (업무 키 menu-improve:menu:{menuId}, AgentJobStartService 가 막는다)</li>
 *   <li>정기 작업이라 요청자가 없다 (ai_job.requested_by_member_id = null). 매장은 작업 행으로 정한다</li>
 *   <li>AI 서비스가 설정되지 않았으면 시작하지 않는다 (실패한 작업만 쌓이지 않게)</li>
 * </ul>
 * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다). 한 매장이 실패해도 다른 매장은 계속한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MenuImproveAutoService {

    /** 한 번에 매장당 새로 시작하는 작업 수 */
    static final int MAX_PER_STORE = 3;

    private final MenuImproveTargetService targetService;
    private final AgentJobStartService agentJobStartService;      // AI 작업 시작은 에이전트 쪽 service 로만
    private final AgentSuggestionService agentSuggestionService;  // 지난 추천 조회도 에이전트 쪽 service 로만
    private final MenuRepository menuRepository;
    private final AppProperties props;

    /** stores: 확인한 매장 수, started: 새로 시작한 작업 수, failed: 처리 중 오류가 난 매장 수 */
    public record Result(int stores, int started, int failed) {}

    public Result runAll() {
        if (!props.aiService().configured()) {
            log.info("메뉴 개선 자동 추천: AI 서비스가 설정되지 않아 건너뜀");
            return new Result(0, 0, 0);
        }
        int stores = 0;
        int started = 0;
        int failed = 0;
        for (Long storeId : menuRepository.findStoreIdsWithMenus(MenuType.MENU)) {
            try {
                started += runStore(storeId);
                stores++;
            } catch (RuntimeException e) {
                log.warn("메뉴 개선 자동 추천 실패: storeId={}", storeId, e);
                failed++;
            }
        }
        return new Result(stores, started, failed);
    }

    /** 매장 하나: 새로 시작한 작업 수 */
    public int runStore(Long storeId) {
        int started = 0;
        for (MenuImproveTargetResponse target : targetService.candidatesOf(storeId).candidates()) {
            if (started >= MAX_PER_STORE) {
                break;
            }
            String key = MenuImproveCheckService.workflowKey(target.menuId());
            List<AgentSuggestionResponse> previous = agentSuggestionService.findByWorkflow(storeId, key, SuggestionType.MENU);
            if (!previous.isEmpty() && sameSituation(previous.get(0).evidence(), target)) {
                continue;
            }
            Map<String, Object> input = Map.of("menuId", target.menuId());
            if (agentJobStartService.start(storeId, null, AgentJobType.MENU_IMPROVE_SUGGEST, key, input, input).created()) {
                started++;
            }
        }
        return started;
    }

    /** 마지막 추천 때(evidence.target, 추천 당시 맥락)와 지금의 원가 · 목표 원가율이 같은지 */
    static boolean sameSituation(Map<String, Object> evidence, MenuImproveTargetResponse now) {
        Object target = evidence == null ? null : evidence.get("target");
        if (!(target instanceof Map<?, ?> then)) {
            return false;
        }
        return sameNumber(then.get("cost"), now.cost()) && sameNumber(then.get("targetCostRate"), now.targetCostRate());
    }

    private static boolean sameNumber(Object value, BigDecimal now) {
        if (value == null || now == null) {
            return false;
        }
        try {
            return new BigDecimal(String.valueOf(value)).compareTo(now) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
