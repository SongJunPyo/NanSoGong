package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.exception.PosMenuFetchException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * POS 메뉴 · 옵션 목록 = 토스플레이스 카탈로그 상품 (#344, docs.tossplace.com/reference/open-api/catalog.html).
 * tossPlaceRestClient 로 GET /merchants/{merchantId}/catalog/items?page=&size= 를 빈 페이지가 올 때까지 읽는다 (로컬은 목업 mock/mappings/tossplace.json).
 * <ul>
 *   <li><b>코드는 이름이다</b> (#352): 토스 주문 응답에는 상품 · 선택지 id 가 없고 이름(title)과 비어 있을 수 있는 code 만 온다.
 *       판매 수집이 같은 코드를 만들 수 있게 {@link #menuCode} · {@link #optionCode} 를 함께 쓴다.</li>
 *   <li>상품 {@code title} → 메뉴 코드 · 이름</li>
 *   <li>옵션은 상품 안 {@code options[]}(옵션 그룹, 예: 온도) 의 {@code choices[]}(선택지, 예: ICE) 하나하나가 POS 옵션이다.
 *       옵션 코드 = "그룹 이름:선택지 이름" (예: 온도:ICE), 이름 = 선택지 이름 (화면은 코드를 함께 보여 줘서 그룹을 구분한다).
 *       이름 안의 \ · : 는 \\ · \: 로 바꿔 넣어, 다른 조합이 같은 코드가 되지 않게 한다 (추가:샷 + 더블 → 추가\:샷:더블, 추가 + 샷:더블 → 추가:샷\:더블)</li>
 *   <li>같은 이름의 상품이 여럿이면 한 메뉴로 합치고 옵션을 모은다 (판매에서 구분할 수 없다). 한 메뉴 안 같은 옵션 코드는 하나만 둔다</li>
 *   <li>판매 중지(SOLD_OUT) · {@code enabled=false} 상품 · 선택지도 넣는다 (지난 판매가 그 코드를 쓸 수 있다)</li>
 *   <li>만든 메뉴 · 옵션 코드가 100자(pos_menu_mapping 칸)를 넘으면 그 상품 · 선택지만 건너뛰고 로그를 남긴다.
 *       판매 저장도 같은 코드를 건너뛰어서 연결할 수 없다 (나머지 메뉴 불러오기를 막지 않는다)</li>
 * </ul>
 * 토스에서 이름을 바꾸면 새 코드가 되어 미연결 행이 새로 생긴다 (옛 행 · 지난 판매는 그대로).
 * 원본 응답 · URL · 키는 오류 메시지 · 로그에 넣지 않는다. 응답 해석은 {@link TossPlaceResponses} 를 함께 쓴다.
 */
@Slf4j
@Service
public class PosMenuClient {

    /** pos_menu_mapping.pos_menu_code · pos_option_code · pos_name 길이 */
    static final int MAX_LENGTH = 100;
    /** 한 번에 달라고 하는 상품 수 (토스 기본값). 토스가 더 적게 줘도 되게, 빈 페이지가 올 때까지 읽는다 */
    static final int PAGE_SIZE = 100;
    /** 상품이 든 페이지 수 한도. 끝나지 않는 응답을 막는다 */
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
     * 토스 옵션 그룹 · 선택지 이름 → POS 옵션 코드 "그룹:선택지" (예: 온도:ICE). 이름 안의 \ · : 는 \\ · \: 로 바꾼다.
     * 판매 수집(#352)도 주문 줄의 optionChoices[].option.title · title 로 같은 코드를 만든다.
     * 카탈로그 옵션에는 그룹이 늘 있어서, 그룹 없이 선택지 이름만으로는 맞는 코드를 만들 수 없다.
     * 주문에 그룹이 없을 때 어떻게 할지는 실제 주문 응답을 보고 판매 수집(#352)이 정한다 (여기서 대신 채우지 않는다).
     *
     * @throws IllegalArgumentException 그룹 · 선택지 이름이 비었을 때
     */
    public static String optionCode(String groupTitle, String choiceTitle) {
        if (groupTitle == null || groupTitle.isBlank() || choiceTitle == null || choiceTitle.isBlank()) {
            throw new IllegalArgumentException("옵션 그룹 · 선택지 이름이 있어야 옵션 코드를 만들 수 있습니다");
        }
        return escape(groupTitle) + ":" + escape(choiceTitle);
    }

    private static String escape(String title) {
        return title.strip().replace("\\", "\\\\").replace(":", "\\:");
    }

    /**
     * @param merchantId 연동의 external_store_id (토스 가맹점 ID)
     * @throws PosMenuFetchException 503: 앱 키 미설정 · 토스에 연결하지 못함 · 오류 응답 (403 은 앱 사용 꺼짐 문구, 429 · 401 · 5xx 는 잠시 후 다시),
     *                               502: 응답 모양이 틀림 (SUCCESS 아님, 이름 · 옵션 그룹의 choices 누락, 페이지가 끝나지 않음)
     */
    public List<PosMenu> fetchMenus(String merchantId) {
        if (!ext.tossplaceConfigured()) {
            throw PosMenuFetchException.unavailable();
        }
        Map<String, Map<String, PosOption>> menus = new LinkedHashMap<>();   // 메뉴 코드 → (옵션 코드 → 옵션), 처음 나온 순서
        for (int page = 1; ; page++) {
            JsonNode items = fetchPage(merchantId, page);
            if (items.isEmpty()) {
                List<PosMenu> result = new ArrayList<>();
                menus.forEach((code, options) -> result.add(new PosMenu(code, code, List.copyOf(options.values()))));
                return result;
            }
            if (page > MAX_PAGES) {
                throw PosMenuFetchException.invalid();
            }
            for (JsonNode item : items) {
                String menuCode = menuCode(text(item, "title"));
                Map<String, PosOption> options = new LinkedHashMap<>();
                addOptions(menuCode, item.get("options"), options);   // 건너뛸 상품도 응답 모양은 확인한다
                if (menuCode.length() > MAX_LENGTH) {
                    log.warn("POS 메뉴 코드가 {}자를 넘어 건너뜀: 길이={}", MAX_LENGTH, menuCode.length());
                    continue;
                }
                Map<String, PosOption> merged = menus.computeIfAbsent(menuCode, k -> new LinkedHashMap<>());
                options.forEach(merged::putIfAbsent);
            }
        }
    }

    private JsonNode fetchPage(String merchantId, int page) {
        byte[] body;
        try {
            body = toss.get()
                    .uri(u -> u.path("/merchants/{merchantId}/catalog/items")
                            .queryParam("page", page).queryParam("size", PAGE_SIZE).build(merchantId))
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
        } catch (HttpStatusCodeException e) {   // 401 · 403 · 429 · 5xx 를 로그에서 구분한다 (응답 원문 · URL 은 남기지 않는다)
            int status = e.getStatusCode().value();
            log.warn("토스 카탈로그 조회 실패: page={}, status={}", page, status);
            throw e instanceof HttpClientErrorException && status == 403
                    ? PosMenuFetchException.appNotEnabled() : PosMenuFetchException.unavailable();
        } catch (RestClientException e) {       // 타임아웃 · 연결 실패 등. 메시지에 URL 이 들어 있어 예외 종류만 남긴다
            log.warn("토스 카탈로그 조회 실패: page={}, 예외={}, 원인={}", page, e.getClass().getSimpleName(),
                    e.getMostSpecificCause().getClass().getSimpleName());
            throw PosMenuFetchException.unavailable();
        }
        return TossPlaceResponses.success(json, body).filter(JsonNode::isArray).orElseThrow(PosMenuFetchException::invalid);
    }

    /**
     * 옵션 그룹들의 선택지를 차례로 펴서 더한다 (이미 있는 옵션 코드는 그대로). 100자를 넘는 옵션 코드는 건너뛴다.
     * 상품의 options 는 없어도 되지만, 있는 그룹의 choices 는 토스 계약상 꼭 있는 배열이라 없거나 배열이 아니면 받지 않는다 (빈 배열은 된다)
     */
    private void addOptions(String menuCode, JsonNode groups, Map<String, PosOption> options) {
        if (groups == null || groups.isNull()) {
            return;
        }
        for (JsonNode group : array(groups)) {
            String groupTitle = text(group, "title");
            for (JsonNode choice : array(group.get("choices"))) {
                String choiceTitle = text(choice, "title");
                String code = optionCode(groupTitle, choiceTitle);
                if (code.length() > MAX_LENGTH) {
                    log.warn("POS 옵션 코드가 {}자를 넘어 건너뜀: 메뉴 코드 길이={}, 옵션 코드 길이={}", MAX_LENGTH, menuCode.length(), code.length());
                    continue;
                }
                options.putIfAbsent(code, new PosOption(code, choiceTitle));
            }
        }
    }

    private Iterable<JsonNode> array(JsonNode node) {
        if (node == null || !node.isArray()) {
            throw PosMenuFetchException.invalid();
        }
        return node;
    }

    /** 앞뒤 공백을 뺀 문자열. 없거나 비었으면 응답 전체를 받지 않는다 (일부만 저장하지 않는다). 길이는 만든 코드로 따진다 */
    private String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isString()) {
            throw PosMenuFetchException.invalid();
        }
        String text = value.asString().strip();
        if (text.isEmpty()) {
            throw PosMenuFetchException.invalid();
        }
        return text;
    }
}
