package com.nansogong.service;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * POS 메뉴 · 옵션 목록 (GET {posBaseUrl}/menus, 목업 mock/mappings/pos.json). 기존 posRestClient 를 쓴다.
 * MVP 는 POS 시뮬레이터라 매장 · 인증을 따로 보내지 않는다. 실제 POS 의 매장 구분 · 인증 전달은 연동 검증 때 정한다.
 * 원본 응답 · URL 은 오류 메시지 · 로그에 넣지 않는다.
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Service
public class PosMenuClient {

    /** pos_menu_mapping.pos_menu_code · pos_option_code · pos_name 길이 */
    static final int MAX_LENGTH = 100;

    private final RestClient pos;
    private final JsonMapper json;

    public PosMenuClient(@Qualifier("posRestClient") RestClient pos, JsonMapper json) {
        this.pos = pos;
        this.json = json;
    }

    /** POS 메뉴 1개와 그 옵션들 */
    public record PosMenu(String code, String name, List<PosOption> options) {}

    public record PosOption(String code, String name) {}

    /**
     * @throws ResponseStatusException 503: POS 에 연결하지 못함 · 오류 응답, 502: 응답 모양이 틀림 (코드 · 이름 누락, 100자 초과, 코드 중복)
     */
    public List<PosMenu> fetchMenus() {
        byte[] body;
        try {
            body = pos.get().uri("/menus").accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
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
        JsonNode menus = root == null ? null : root.get("menus");
        if (menus == null || !menus.isArray()) {
            throw invalid();
        }

        List<PosMenu> result = new ArrayList<>();
        Set<String> menuCodes = new HashSet<>();
        for (JsonNode menu : menus) {
            String code = text(menu, "posMenuId");
            if (!menuCodes.add(code)) {
                throw invalid();   // 같은 메뉴 코드가 두 번: 어느 이름이 맞는지 모른다
            }
            result.add(new PosMenu(code, text(menu, "name"), options(menu.get("options"))));
        }
        return result;
    }

    /** 옵션이 없으면 빈 배열 또는 칸 없음 */
    private List<PosOption> options(JsonNode options) {
        if (options == null || options.isNull()) {
            return List.of();
        }
        if (!options.isArray()) {
            throw invalid();
        }
        List<PosOption> result = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (JsonNode option : options) {
            String code = text(option, "posOptionId");
            if (!codes.add(code)) {
                throw invalid();
            }
            result.add(new PosOption(code, text(option, "name")));
        }
        return result;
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

    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "POS 메뉴 응답을 확인할 수 없어요. 잠시 후 다시 시도해 주세요");
    }
}
