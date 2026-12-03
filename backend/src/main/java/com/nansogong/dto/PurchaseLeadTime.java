package com.nansogong.dto;

/**
 * 거래처 배송 기간 (주문부터 도착까지 일수, #327 후속). 재고 운영 기준이 PurchaseSupplierService.leadTimesOf 로 읽는다.
 *
 * @param days       배송 기간 (0 이상)
 * @param source     MANUAL = 사장님이 거래처에 넣은 값, RECEIPTS = 최근 입고 기록(주문일 → 첫 도착일)의 중앙값
 * @param orderCount RECEIPTS 일 때 계산에 쓴 발주 수 (MANUAL 이면 0)
 */
public record PurchaseLeadTime(int days, Source source, int orderCount) {

    public enum Source {
        MANUAL,
        RECEIPTS
    }
}
