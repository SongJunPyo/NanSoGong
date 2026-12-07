package com.nansogong.service;

import com.nansogong.dto.AgentRunningJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.MenuImproveSuggestionResponse;
import com.nansogong.dto.MenuImproveSuggestionSummaryResponse;
import com.nansogong.dto.MenuImproveTargetResponse;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Menu;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.MenuRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * AI 메뉴 개선 추천 화면 API (#185, 결정 #122 D안). 대상 판단 · 맥락 · 저장 전 확인은 {@link MenuImproveTargetService}.
 * <ul>
 *   <li>사장님이 후보 메뉴를 골라 작업을 시작한다 → Python 이 맥락을 읽고 MENU 제안 1개를 저장한다 (한 작업 = 제안 1개)</li>
 *   <li>추천은 개선 방향 글 · 새 이름 제안까지다. 금액(참고 판매가)은 서버가 지금 원가 ÷ 목표 원가율로 계산한다</li>
 *   <li>추천만으로 메뉴 · 레시피 · 판매가를 바꾸지 않는다 (수정은 UF-15 메뉴 관리에서 사장님이 직접)</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class MenuImproveService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final StoreService storeService;
    private final MenuImproveTargetService targetService;
    private final MenuImproveCheckService checkService;
    private final AgentJobStartService agentJobStartService;      // AI 작업 시작은 에이전트 쪽 service 로만
    private final AgentSuggestionService agentSuggestionService;  // 제안 조회도 에이전트 쪽 service 로만
    private final MenuRepository menuRepository;

    /**
     * 개선 추천 시작. 같은 메뉴의 추천이 진행 중이면 후보 검사 없이 그 작업 (created = false). 아니면 지금 후보인 메뉴만 (아니면 400).
     * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다).
     */
    public AgentJobStartService.Started start(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        // 진행 중이면 후보 검사보다 먼저 그 작업을 돌려준다 (도는 사이 단가가 바뀌어 후보에서 빠져도 400 이 아니라 200)
        var active = agentJobStartService.findActive(storeId, AgentJobType.MENU_IMPROVE_SUGGEST, MenuImproveCheckService.workflowKey(menuId));
        if (active.isPresent()) {
            return new AgentJobStartService.Started(active.get(), false);
        }
        targetService.requireTarget(memberId, storeId, menuId);
        Map<String, Object> input = Map.of("menuId", menuId);
        return agentJobStartService.start(storeId, memberId, AgentJobType.MENU_IMPROVE_SUGGEST,
                MenuImproveCheckService.workflowKey(menuId), input, input);
    }

    /**
     * 이 메뉴의 진행 중인 개선 추천 작업 (#574). 시작과 같은 업무 키로 찾으므로 매일 05:00 자동 시작한 작업도 나온다. 없으면 runningJob = null.
     * 메뉴는 확인하지 않는다: 작업을 매장 번호와 함께 찾으므로 없는 · 다른 매장 메뉴는 null 이다
     */
    public AgentRunningJobResponse running(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        return new AgentRunningJobResponse(agentJobStartService.findRunning(storeId, AgentJobType.MENU_IMPROVE_SUGGEST,
                MenuImproveCheckService.workflowKey(menuId)).orElse(null));
    }

    /** 한 메뉴의 개선 추천 (최근 것부터). 삭제한 메뉴의 지난 추천도 볼 수 있다 */
    @Transactional(readOnly = true)
    public List<MenuImproveSuggestionSummaryResponse> list(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        menu(storeId, menuId);
        return agentSuggestionService.findByWorkflow(storeId, MenuImproveCheckService.workflowKey(menuId), SuggestionType.MENU).stream()
                .map(s -> {
                    MenuImproveCheckService.Payload p = checkService.payloadOf(s.payload());
                    return new MenuImproveSuggestionSummaryResponse(s.suggestionId(), menuId, p.suggestedName(), p.direction(), s.createdAt());
                })
                .toList();
    }

    /** 추천 한 건: 원가 · 이익 · 참고 판매가는 지금 레시피 · 단가 · 목표 원가율로 다시 계산한다 (추천 뒤 바뀌었을 수 있다) */
    @Transactional(readOnly = true)
    public MenuImproveSuggestionResponse detail(Long memberId, Long storeId, Long menuId, Long suggestionId) {
        AgentSuggestionResponse s = agentSuggestionService.get(memberId, storeId, suggestionId);   // 매장 권한 · 다른 매장 번호 404
        if (s.suggestionType() != SuggestionType.MENU || !MenuImproveCheckService.workflowKey(menuId).equals(s.workflowKey())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "추천을 찾을 수 없어요");
        }
        Menu menu = menu(storeId, menuId);
        MenuImproveCheckService.Payload p = checkService.payloadOf(s.payload());
        MenuImproveTargetService.Evaluation e = targetService.evaluateOne(storeId, menu);
        MenuImproveTargetResponse current = e.target();

        BigDecimal price = current == null ? null : MenuSuggestService.suggestedPrice(current.cost(), current.targetCostRate());
        BigDecimal rate = price == null ? null : current.cost().multiply(HUNDRED).divide(price, 1, RoundingMode.HALF_UP);
        BigDecimal profit = price == null ? null : price.subtract(current.cost()).setScale(2, RoundingMode.HALF_UP);
        return new MenuImproveSuggestionResponse(s.suggestionId(), menuId, menu.getName(), menu.isDeleted(), p.direction(), p.suggestedName(),
                current, e.excluded(), price, rate, profit, s.evidence() == null ? Map.of() : s.evidence(), s.createdAt());
    }

    private Menu menu(Long storeId, Long menuId) {
        return menuRepository.findByIdAndStoreId(menuId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메뉴를 찾을 수 없어요"));
    }
}
