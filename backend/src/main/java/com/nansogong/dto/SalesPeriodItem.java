package com.nansogong.dto;

import com.nansogong.model.SalesDeductStatus;

import java.time.LocalDate;

/**
 * 기간(영업일) 판매 항목 하나 (SalesOrderItemRepository.findPeriodItems, #140 원가율 · 비용 구성).
 * 재료 원가는 원래 판매의 영업일로 모으므로, 취소가 나중에 들어와도 businessDate 는 판매 영업일이다.
 * 서버 안에서만 쓰는 값이라 화면 응답으로 그대로 내보내지 않는다.
 *
 * @param salesOrderItemId 판매 항목 번호 (DONE 이면 재고 원가 조회에 넘긴다, #146)
 * @param businessDate     주문의 영업일 (한국 날짜)
 * @param quantity         판매 수량
 * @param canceledQuantity 지금까지의 누적 취소 수량. 남은 수량 = quantity − canceledQuantity
 * @param deductStatus     재고 차감 상태. PENDING · NEEDS_FIX 는 원가 미확인, SKIPPED 는 반영률 대상에서 뺀다
 */
public record SalesPeriodItem(Long salesOrderItemId, LocalDate businessDate, int quantity, int canceledQuantity,
                              SalesDeductStatus deductStatus) {

    /** 남은 판매 수량 (0 이면 전부 취소) */
    public int netQuantity() {
        return quantity - canceledQuantity;
    }
}
