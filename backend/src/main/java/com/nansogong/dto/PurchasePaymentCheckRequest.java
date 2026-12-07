package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 결제 확인 요청 (#408): 쇼핑몰이 돌려보낸 주문서 번호. 결제 완료로 믿지 않고 주문서를 찾는 데만 쓴다 */
public record PurchasePaymentCheckRequest(@NotBlank @Size(max = 100) String checkoutId) {
}
