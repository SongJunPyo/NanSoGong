package com.nansogong.service;

import com.nansogong.model.Menu;
import com.nansogong.model.MenuType;
import com.nansogong.repository.MenuRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/**
 * AI 메뉴 개선 추천 (#185) 제안 모양 · 저장 전 확인 · 업무 키.
 * 에이전트 제안 저장이 부르므로 메뉴 표 읽기만 한다 (원가 계산 · 레시피 · 에이전트 쪽 service 를 부르지 않아 서로 부르는 고리가 없다).
 */
@Service
@RequiredArgsConstructor
public class MenuImproveCheckService {

    static final int MAX_DIRECTION_LENGTH = 1000;
    static final int MAX_NAME_LENGTH = 100;   // menu.name (MenuRequest 와 같은 기준)

    private final MenuRepository menuRepository;
    private final JsonMapper jsonMapper;

    /** 개선 추천 업무 키의 앞부분. 제안 목록 · 홈 분석 기준 시각이 이 앞부분으로 개선 추천을 뺀다 */
    public static final String WORKFLOW_KEY_PREFIX = "menu-improve:menu:";

    /** 개선 추천 업무 키: 메뉴마다 진행 중 작업 하나 (가장 길어도 37자) */
    public static String workflowKey(Long menuId) {
        return WORKFLOW_KEY_PREFIX + menuId;
    }

    /**
     * 제안 payload (contracts/menu-improve/suggestion.request.json).
     *
     * @param menuId        대상 메뉴 (작업 입력과 같아야 한다)
     * @param direction     개선 방향 글 (1 ~ 1000자)
     * @param suggestedName 새 이름 제안 (이름을 바꾸지 않으면 null)
     */
    public record Payload(Long menuId, String direction, String suggestedName) {}

    /**
     * 메뉴 개선 추천 제안을 저장하기 전 마지막 확인 (에이전트 제안 저장이 부른다). Python 이 먼저 같은 기준으로 고친다. 어기면 400:
     * 작업의 메뉴와 다름 · 개선 방향이 비었거나 1000자 초과 · 새 이름이 빈 글이거나 100자 초과
     * · 새 이름이 지금 이름이나 다른 기본 메뉴(판매 중지 · 삭제 포함) 이름과 같음 (띄어쓰기 · 영문 대소문자 무시)
     */
    @Transactional(readOnly = true)
    public void checkSuggestion(Long storeId, Long jobMenuId, Map<String, Object> payload) {
        Payload p = payloadOf(payload);
        if (p.menuId() == null || !p.menuId().equals(jobMenuId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "작업의 메뉴와 다른 메뉴의 개선 추천이에요");
        }
        // 길이는 저장되는 원래 값으로 본다 (#188 리뷰: 공백을 지운 값으로 보면 저장 값이 한도를 넘을 수 있다)
        if (p.direction() == null || p.direction().isBlank() || p.direction().length() > MAX_DIRECTION_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "개선 방향은 1~" + MAX_DIRECTION_LENGTH + "자로 써 주세요");
        }
        if (p.suggestedName() == null) {
            return;
        }
        String name = p.suggestedName().strip();
        if (name.isEmpty() || p.suggestedName().length() > MAX_NAME_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "새 이름은 1~" + MAX_NAME_LENGTH + "자예요. 이름을 바꾸지 않으면 null 로 보내 주세요");
        }
        String key = RecipeDraftService.sameNameKey(name);
        for (Menu menu : menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU)) {
            if (RecipeDraftService.sameNameKey(menu.getName()).equals(key)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, menu.getId().equals(jobMenuId)
                        ? "새 이름이 지금 이름과 같아요. 이름을 바꾸지 않으면 null 로 보내 주세요"
                        : "기존 메뉴와 이름이 같아요: " + name);
            }
        }
    }

    /** payload 읽기. 모양이 다르면 400 */
    public Payload payloadOf(Map<String, Object> payload) {
        Payload p;
        try {
            p = jsonMapper.convertValue(payload == null ? Map.of() : payload, Payload.class);
        } catch (RuntimeException e) {
            p = null;
        }
        if (p == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "메뉴 개선 추천의 메뉴 번호 · 개선 방향 · 새 이름을 읽을 수 없어요");
        }
        return p;
    }
}
