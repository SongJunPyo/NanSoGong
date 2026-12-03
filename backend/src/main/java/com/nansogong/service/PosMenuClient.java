package com.nansogong.service;

import com.nansogong.common.AppProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * POS 메뉴 · 옵션 목록 = 토스플레이스 카탈로그 상품 (#344, docs.tossplace.com/reference/open-api/catalog.html).
 * tossPlaceRestClient 로 GET /merchants/{merchantId}/catalog/items?page=&size= 를 끝 페이지까지 읽는다 (로컬은 목업 mock/mappings/tossplace.json).
 * <ul>
 *   <li><b>코드는 이름이다</b> (#352): 토스 주문 응답에는 상품 · 선택지 id 가 없고 이름(title)과 비어 있을 수 있는 code 만 온다.
 *       판매 수집이 같은 코드를 만들 수 있게 {@link #menuCode} · {@link #optionCode} 를 함께 쓴다.</li>
 *   <li>상품 {@code title} → 메뉴 코드 · 이름</li>
 *   <li>옵션은 상품 안 {@code options[]}(옵션 그룹, 예: 온도) 의 {@code choices[]}(선택지, 예: ICE) 하나하나가 POS 옵션이다.
 *       옵션 코드 = "그룹 이름:선택지 이름" (예: 온도:ICE), 이름 = 선택지 이름</li>
 *   <li>같은 이름의 상품이 여럿이면 한 메뉴로 합치고 옵션을 모은다 (판매에서 구분할 수 없다). 한 메뉴 안 같은 옵션 코드는 하나만 둔다</li>
 *   <li>판매 중지(SOLD_OUT) · {@code enabled=false} 상품 · 선택지도 넣는다 (지난 판매가 그 코드를 쓸 수 있다)</li>
 * </ul>
 * 토스에서 이름을 바꾸면 새 코드가 되어 미연결 행이 새로 생긴다 (옛 행 · 지난 판매는 그대로).
 * 원본 응답 · URL · 키는 오류 메시지 · 로그에 넣지 않는다.
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Service
public class PosMenuClient {

    /** pos_menu_mapping.pos_menu_code · pos_option_code · pos_name 길이 */
    static final int MAX_LENGTH = 100;
    /** 한 번에 받는 상품 수 (토스 기본값). 이보다 적게 오면 마지막 페이지다 */
    static final int PAGE_SIZE = 100;
    /** 끝나지 않는 응답을 막는다 (상품 10,000개) */
    static final int MAX_PAGES = 100;

    private final RestClient toss;
    private final JsonMapper json;
    private final AppProperties.External ext;

    public PosMenuClient(@Qualifier("tossPlaceRestClient") RestClient toss, JsonMapper json, AppProperties props) {
        this.toss = toss;
        this.json = json;
        this.ext = props.external();
    }

    /** POS 메뉴 1개와 그 옵션들 */
    public record PosMenu(String code, String name, List<PosOption> options) {}

    public record PosOption(String code, String name) {}

    /** 토스 상품 이름 → POS 메뉴 코드 (앞뒤 공백 제거). 판매 수집(#352)도 주문 줄의 item.title 로 같은 코드를 만든다 */
    public static String menuCode(String itemTitle) {
        return itemTitle.strip();
    }

    /**
     * 토스 옵션 그룹 · 선택지 이름 → POS 옵션 코드 "그룹:선택지" (예: 온도:ICE).
     * 판매 수집(#352)도 주문 줄의 optionChoices[].option.title · title 로 같은 코드를 만든다. 주문에 그룹이 없으면 선택지 이름만 쓴다
     */
    public static String optionCode(String groupTitle, String choiceTitle) {
        String choice = choiceTitle.strip();
        return groupTitle == null || groupTitle.isBlank() ? choice : groupTitle.strip() + ":" + choice;
    }

    /**
     * @param merchantId 연동의 external_store_id (토스 가맹점 ID)
     * @throws ResponseStatusException 503: 앱 키 미설정 · 토스에 연결하지 못함 · 오류 응답(403 앱 사용 안 켬 · 429 호출 제한 포함),
     *                                 502: 응답 모양이 틀림 (SUCCESS 아님, 이름 누락, 이름 · 코드 100자 초과, 페이지가 끝나지 않음)
     */
    public List<PosMenu> fetchMenus(String merchantId) {
        if (!ext.tossplaceConfigured()) {
            throw unavailable();
        }
        Map<String, Map<String, PosOption>> menus = new LinkedHashMap<>();   // 메뉴 코드 → (옵션 코드 → 옵션), 처음 나온 순서
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode items = fetchPage(merchantId, page);
            for (JsonNode item : items) {
                Map<String, PosOption> options = menus.computeIfAbsent(checked(menuCode(text(item, "title"))), k -> new LinkedHashMap<>());
                addOptions(item.get("options"), options);
            }
            if (items.size() < PAGE_SIZE) {
                List<PosMenu> result = new ArrayList<>();
                menus.forEach((code, options) -> result.add(new PosMenu(code, code, List.copyOf(options.values()))));
                return result;
            }
        }
        throw invalid();
    }

    private JsonNode fetchPage(String merchantId, int page) {
        byte[] body;
        try {
            body = toss.get()
                    .uri(u -> u.path("/merchants/{merchantId}/catalog/items")
                            .queryParam("page", page).queryParam("size", PAGE_SIZE).build(merchantId))
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
        } catch (HttpClientErrorException e) {
            throw e.getStatusCode().value() == 403 ? appNotEnabled() : unavailable();
        } catch (RestClientException e) {
            throw unavailable();
        }
        if (body == null || body.length == 0) {
            throw invalid();
        }
        JsonNode root;
        try {
            root = json.readTree(body);   // 바이트로 읽어서 Content-Type 에 charset 이 없어도 한글을 UTF-8 로 읽는다
        } catch (JacksonException e) {
            throw invalid();
        }
        if (root == null || !root.isObject()) {
            throw invalid();
        }
        JsonNode resultType = root.get("resultType");
        JsonNode items = root.get("success");
        if (resultType == null || !"SUCCESS".equals(resultType.asString()) || items == null || !items.isArray()) {
            throw invalid();
        }
        return items;
    }

    /** 옵션 그룹들의 선택지를 차례로 펴서 더한다 (이미 있는 옵션 코드는 그대로). 그룹 · 선택지가 없으면 빈 배열 또는 칸 없음 */
    private void addOptions(JsonNode groups, Map<String, PosOption> options) {
        for (JsonNode group : array(groups)) {
            String groupTitle = text(group, "title");
            for (JsonNode choice : array(group.get("choices"))) {
                String choiceTitle = text(choice, "title");
                options.putIfAbsent(checked(optionCode(groupTitle, choiceTitle)), new PosOption(optionCode(groupTitle, choiceTitle), choiceTitle));
            }
        }
    }

    /** 만든 코드도 pos_menu_mapping 칸 길이(100자)를 넘으면 응답 전체를 받지 않는다 */
    private String checked(String code) {
        if (code.length() > MAX_LENGTH) {
            throw invalid();
        }
        return code;
    }

    private Iterable<JsonNode> array(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw invalid();
        }
        return node;
    }

    /** 앞뒤 공백을 뺀 문자열. 비었거나 100자를 넘으면 응답 전체를 받지 않는다 (일부만 저장하지 않는다) */
    private String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isString()) {
            throw invalid();
        }
        String text = value.asString().strip();
        if (text.isEmpty() || text.length() > MAX_LENGTH) {
            throw invalid();
        }
        return text;
    }

    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "POS 메뉴를 불러오지 못했어요. 잠시 후 다시 시도해 주세요");
    }

    private ResponseStatusException appNotEnabled() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "토스 POS 에서 난소공 앱 사용이 꺼져 있어 메뉴를 불러오지 못했어요");
    }

    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "POS 메뉴 응답을 확인할 수 없어요. 잠시 후 다시 시도해 주세요");
    }
}
