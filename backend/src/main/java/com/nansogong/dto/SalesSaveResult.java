package com.nansogong.dto;

import java.util.List;

/**
 * SalesService.saveOrders 결과 요약.
 *
 * @param saved          새로 저장한 주문 수
 * @param duplicated     이미 저장돼 있어서 건너뛴 주문 수
 * @param failedOrderIds 저장하지 못한 POS 주문번호. 다시 보내도 중복 저장되지 않으니 그대로 재시도하면 된다
 */
public record SalesSaveResult(int saved, int duplicated, List<String> failedOrderIds) {
}
