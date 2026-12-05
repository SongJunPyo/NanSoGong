package com.nansogong.dto;

import com.nansogong.model.PurchaseOrderChannel;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 거래처 등록 요청 (#189). 출처는 서버가 REGISTERED 로 정한다.
 *
 * @param name         거래처 이름. 앞뒤 공백을 지운 이름이 같은 매장에 이미 있으면 409
 * @param orderChannel 주문 방식: API 연동 / BROWSER 쇼핑몰 자동 주문 / MANUAL 사장님 직접 주문.
 *                     API 를 골라도 지금은 값만 저장한다 (연동 연결 · 전송은 발주 실행 기능에서)
 * @param contact      연락처 · 사이트 주소 (자유 입력)
 * @param leadTimeDays 주문부터 도착까지 기본 일수 (0 = 당일). 모르면 비운다
 * @param mallKey      제휴 쇼핑몰 키 (app.purchase.partner-malls 의 key, #463). 그 제휴몰을 거래처로 등록할 때만.
 *                     설정에 없는 키 · BROWSER 가 아닌 주문 방식이면 400, 같은 매장에 이미 그 키 거래처가 있으면 409
 */
public record PurchaseSupplierCreateRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull PurchaseOrderChannel orderChannel,
        @Size(max = 255) String contact,
        @PositiveOrZero @Max(365) Integer leadTimeDays,
        @Size(max = 50) String mallKey
) {}
