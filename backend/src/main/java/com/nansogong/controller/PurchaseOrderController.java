package com.nansogong.controller;

import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchaseOrderCreateRequest;
import com.nansogong.dto.PurchaseOrderResponse;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.dto.PurchaseReceiptRequest;
import com.nansogong.dto.PurchaseReceiptResponse;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.service.PurchaseNeedService;
import com.nansogong.service.PurchaseOrderService;
import com.nansogong.service.PurchaseReceiptService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 발주 · 입고: 직접 발주 등록 · 목록 · 상세 · 입고 확정 (UF-13 직접 주문 등록, UF-14 1 ~ 3) · 발주 필요 목록 (UF-12 1단계) */
@RestController
@RequestMapping("/api/stores/{storeId}/purchase-orders")
@RequiredArgsConstructor
public class PurchaseOrderController {

    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseReceiptService purchaseReceiptService;
    private final PurchaseNeedService purchaseNeedService;

    /**
     * 직접 발주 등록 (밖에서 이미 주문한 내용). 두 번 눌러도 한 번만 등록되게 하려면 화면이 Idempotency-Key 헤더(UUID 등)를 보낸다.
     * 같은 키로 다시 보내면 새로 만들지 않고 처음 발주를 돌려준다.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PurchaseOrderResponse create(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
                                        @Valid @RequestBody PurchaseOrderCreateRequest request) {
        return purchaseOrderService.createManual(memberId(jwt), storeId, request, idempotencyKey);
    }

    /** 발주 목록. ?status=REQUESTED&status=PARTIALLY_RECEIVED (상태별). 기본은 최근 등록순 */
    @GetMapping
    public Page<PurchaseOrderSummaryResponse> orders(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                     @RequestParam(name = "status", required = false) List<PurchaseOrderStatus> statuses,
                                                     @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return purchaseOrderService.getOrders(memberId(jwt), storeId, statuses, pageable);
    }

    /**
     * 발주 필요 목록 (#222): 부족 품목의 필요량(목표 − 추정 재고 − 입고 예정) · 구매 수량 · 주 거래처,
     * 그리고 먼저 할 일(초기 재고 · 실사)이 있는 품목. 사유는 reasons. 저장하지 않고 요청 때 계산한다
     */
    @GetMapping("/needs")
    public List<PurchaseNeedResponse> needs(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return purchaseNeedService.getNeeds(memberId(jwt), storeId);
    }

    /** 발주 상세: 줄마다 주문 · 도착 · 정상 · 남은 수량 */
    @GetMapping("/{purchaseOrderId}")
    public PurchaseOrderResponse order(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                       @PathVariable Long purchaseOrderId) {
        return purchaseOrderService.getOrder(memberId(jwt), storeId, purchaseOrderId);
    }

    /**
     * 입고 확정. 정상 수량만 재고에 더한다. 화면을 열 때 만든 Idempotency-Key 를 보내면, 같은 키로 다시 보내도(두 번 누름 · 재시도)
     * 한 번만 반영하고 처음 결과를 돌려준다 (replayed = true).
     */
    @PostMapping("/{purchaseOrderId}/receipts")
    @ResponseStatus(HttpStatus.CREATED)
    public PurchaseReceiptResponse confirmReceipt(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                  @PathVariable Long purchaseOrderId,
                                                  @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
                                                  @Valid @RequestBody PurchaseReceiptRequest request) {
        return purchaseReceiptService.confirm(memberId(jwt), storeId, purchaseOrderId, request, idempotencyKey);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
