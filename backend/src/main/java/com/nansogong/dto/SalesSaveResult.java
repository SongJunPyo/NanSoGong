package com.nansogong.dto;

import java.util.List;

/**
 * SalesService.saveOrders 결과 요약.
 *
 * @param saved          새로 저장한 주문 수
 * @param cancelUpdated  이미 있던 주문 중 취소 수량을 늘려 반영한 주문 수
 * @param duplicated     이미 저장돼 있고 반영할 변화가 없어서 건너뛴 주문 수 (같은 데이터 · 오래된 데이터 포함)
 * @param failedOrderIds 저장하지 못한 POS 주문번호 (DB 연결 끊김 같은 일시적인 실패). 다시 보내도 중복 저장되지 않으니
 *                       그대로 재시도하면 된다. 값이 틀린 주문은 PosOrder 를 만들 때 이미 걸러진다
 */
public record SalesSaveResult(int saved, int cancelUpdated, int duplicated, List<String> failedOrderIds) {
}
