package com.nansogong.model;

import java.math.BigDecimal;

/**
 * 판매 항목의 옵션 하나 (sales_order_item.options JSONB 배열의 원소). JSON 키는 이 record 이름 그대로 camelCase.
 *
 * @param code   POS 옵션 코드 원문
 * @param name   판매 당시 옵션 이름
 * @param qty    메뉴 1개당 옵션 수량 (아메리카노 2잔 + 샷 1 → qty 1, 실제 샷은 2개)
 * @param price  옵션 1개 가격
 * @param menuId resolve 로 찾은 옵션 메뉴. 못 찾았거나 제외된 옵션이면 null
 */
public record SalesOrderItemOption(String code, String name, int qty, BigDecimal price, Long menuId) {
}
