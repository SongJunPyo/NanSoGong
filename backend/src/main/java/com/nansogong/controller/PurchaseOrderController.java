package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.PurchaseManualResultRequest;
import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchaseOrderCancelRequest;
import com.nansogong.dto.PurchaseOrderCreateRequest;
import com.nansogong.dto.PurchaseOrderLineCloseRequest;
import com.nansogong.dto.PurchaseOrderResponse;
import com.nansogong.dto.PurchaseOrderSendResolveRequest;
import com.nansogong.dto.PurchaseOrderSendResponse;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.dto.PurchaseQueueResponse;
import com.nansogong.dto.PurchaseReceiptRequest;
import com.nansogong.dto.PurchaseReceiptResponse;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.service.PurchaseCheckoutService;
import com.nansogong.dto.PurchasePaymentCheckRequest;
import com.nansogong.service.PurchaseNeedService;
import com.nansogong.service.PurchaseOrderSendService;
import com.nansogong.service.PurchaseOrderService;
import com.nansogong.service.PurchaseReceiptService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

/** 발주 · 입고: 직접 발주 등록 · 목록 · 상세 · 입고 확정 (UF-13 직접 주문 등록, UF-14 1 ~ 3) · 발주 필요 목록 (UF-12 1단계) · 줄 잔량 닫기 · 발주 취소 (#244) · 승인 발주 보내기 상태 · 다시 보내기 · 결과 정하기 (#408) · 쇼핑몰 주문 대기 · 품목 빼기 (#464) */
@RestController
@RequestMapping("/api/stores/{storeId}/purchase-orders")
@RequiredArgsConstructor
public class PurchaseOrderController {

    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseReceiptService purchaseReceiptService;
    private final PurchaseNeedService purchaseNeedService;
    private final PurchaseOrderSendService purchaseOrderSendService;
    private final PurchaseCheckoutService purchaseCheckoutService;

    /**
     * 직접 발주 등록 (밖에서 이미 주문한 내용). 두 번 눌러도 한 번만 등록되게 하려면 화면이 Idempotency-Key 헤더(UUID 등)를 보낸다.
     * 같은 키로 다시 보내면 새로 만들지 않고 처음 발주를 돌려준다.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PurchaseOrderResponse create(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
                                        @Valid @RequestBody PurchaseOrderCreateRequest request) {
        return purchaseOrderService.createManual(LoginMember.id(jwt), storeId, request, idempotencyKey);
    }

    /**
     * 발주 목록. ?status=REQUESTED&status=PARTIALLY_RECEIVED (상태별). 기본은 최근 등록순.
     * 쇼핑몰 주문서 상태(checkoutState) · API 거래처 보내기 상태(sendStatus)를 함께 준다 (해당 발주만, 발주 현황 화면용)
     */
    @GetMapping
    public Page<PurchaseOrderSummaryResponse> orders(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                     @RequestParam(name = "status", required = false) List<PurchaseOrderStatus> statuses,
                                                     @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return purchaseOrderService.getOrders(LoginMember.id(jwt), storeId, statuses, pageable)
                .map(order -> order.withProgress(purchaseCheckoutService.checkoutStateOf(storeId, order),
                        purchaseOrderSendService.sendStatusOf(storeId, order)));
    }

    /**
     * 발주 필요 목록 (#222): 부족 품목의 필요량(목표 − 추정 재고 − 입고 예정) · 구매 수량 · 주 거래처,
     * 그리고 먼저 할 일(초기 재고 · 실사)이 있는 품목. 사유는 reasons. 저장하지 않고 요청 때 계산한다
     */
    @GetMapping("/needs")
    public List<PurchaseNeedResponse> needs(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return purchaseNeedService.getNeeds(LoginMember.id(jwt), storeId);
    }

    /**
     * 쇼핑몰 주문 대기 목록 (#464): 쇼핑몰별로 승인한 품목 · 금액(상품 금액 · 배송비 합 · 금액 상한). 빼지 않은 줄만. 없으면 빈 목록.
     * [주문서 만들기]를 누르기 전까지 여기에 모인다
     */
    @GetMapping("/queues")
    public List<PurchaseQueueResponse> queues(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return purchaseOrderService.getQueues(LoginMember.id(jwt), storeId);
    }

    /**
     * 주문 대기에서 품목 빼기 (#464): [주문서 만들기] 전에만. 뺀 품목은 입고 예정에서 빠지고 금액을 다시 계산한다. 마지막 품목을 빼면 발주가 취소된다.
     * 이미 뺀 품목이면 그대로 200. 주문 대기가 아닌 발주 · 끝난 품목은 409
     */
    @PostMapping("/{purchaseOrderId}/lines/{lineId}/removal")
    public PurchaseOrderResponse removeQueueLine(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                 @PathVariable Long purchaseOrderId, @PathVariable Long lineId) {
        return purchaseOrderService.removeQueueLine(LoginMember.id(jwt), storeId, purchaseOrderId, lineId);
    }

    /**
     * 단골 가게 주문 결과 입력 (#423): 가게에 연락해 주문한 실제 수량 · 단가 · 배송비 → 발주 REQUESTED · 결제 UNKNOWN (금액은 서버가 계산).
     * 단골 가게 주문 대기만 (아니면 409). 남은 품목을 모두 보낸다: 빠진 품목 · 없는 품목 · 같은 품목 두 번 · 모두 0 · 주문한 품목의 단가 없음은 400.
     * qty 0 = 주문 안 함 (그 품목은 입고 예정에서 빠진다). 같은 내용을 다시 보내면 처음 결과를 그대로 준다
     */
    @PostMapping("/{purchaseOrderId}/manual-result")
    public PurchaseOrderResponse recordManualResult(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                    @PathVariable Long purchaseOrderId, @Valid @RequestBody PurchaseManualResultRequest request) {
        return purchaseOrderService.recordManualResult(LoginMember.id(jwt), storeId, purchaseOrderId, request);
    }

    /** 발주 상세: 줄마다 주문 · 도착 · 정상 · 남은 수량 */
    @GetMapping("/{purchaseOrderId}")
    public PurchaseOrderResponse order(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                       @PathVariable Long purchaseOrderId) {
        return purchaseOrderService.getOrder(LoginMember.id(jwt), storeId, purchaseOrderId)
                .withCheckout(purchaseCheckoutService.view(storeId, purchaseOrderId));
    }

    /**
     * 쇼핑몰 결제 확인 (#408): 돌아오기 화면 · [결제 확인]. 쇼핑몰 주문 내역(LIST_ORDERS)으로 확인한다 (202, 발주 상세).
     * 화면은 발주 상세를 다시 읽어 checkout.state 가 PAID 인지 본다. 이 매장의 주문서가 아니면 404
     */
    @PostMapping("/payment-checks")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PurchaseOrderResponse checkPayment(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                              @Valid @RequestBody PurchasePaymentCheckRequest request) {
        return purchaseCheckoutService.checkPayment(LoginMember.id(jwt), storeId, request.checkoutId());
    }

    /** 결제만 남은 주문서 목록 (#408, 결제 확인 전 · 만료 전). 최근 것부터 */
    @GetMapping("/checkouts")
    public List<PurchaseOrderResponse> awaitingPayments(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return purchaseCheckoutService.awaitingPayments(LoginMember.id(jwt), storeId);
    }

    /**
     * 쇼핑몰 주문서 만들기 (#408): 주문 대기를 실행기에 CREATE_CHECKOUT 으로 보낸다. 새로 만들면 201, 진행 중인 주문서가 있으면 그 발주 200.
     * 쇼핑몰을 연결하지 않았으면 409 MALL_AUTH_REQUIRED, 주문 대기가 아님 · 승인 범위와 다름 · 도착 기한 지남 · 옵션 이름 없음 409
     */
    @PostMapping("/{purchaseOrderId}/checkouts")
    public ResponseEntity<PurchaseOrderResponse> createCheckout(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                                @PathVariable Long purchaseOrderId) {
        PurchaseCheckoutService.Created created = purchaseCheckoutService.create(LoginMember.id(jwt), storeId, purchaseOrderId);
        return ResponseEntity.status(created.created() ? HttpStatus.CREATED : HttpStatus.OK).body(created.order());
    }

    /**
     * 줄 잔량 닫기: 다 오지 않은 줄을 더 받지 않고 끝낸다 (이유 필수). 입고 예정에서 빠진다.
     * 이미 닫힌 줄이면 그대로 200. 결과 불명 발주 · 다 받은 줄은 409
     */
    @PostMapping("/{purchaseOrderId}/lines/{lineId}/close")
    public PurchaseOrderResponse closeLine(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                           @PathVariable Long purchaseOrderId, @PathVariable Long lineId,
                                           @Valid @RequestBody PurchaseOrderLineCloseRequest request) {
        return purchaseOrderService.closeLine(LoginMember.id(jwt), storeId, purchaseOrderId, lineId, request.reason());
    }

    /**
     * 발주 취소: 잘못 등록한 직접 발주 · 전송 전 발주를 기록에서 끝낸다 (실제 주문 취소가 아니다). 도착한 수량이 있으면 409,
     * 이미 보낸 API · 쇼핑몰 주문은 400. 본문은 비워도 된다
     */
    @PostMapping("/{purchaseOrderId}/cancel")
    public PurchaseOrderResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @PathVariable Long purchaseOrderId,
                                        @Valid @RequestBody(required = false) PurchaseOrderCancelRequest request) {
        return purchaseOrderService.cancel(LoginMember.id(jwt), storeId, purchaseOrderId, request == null ? null : request.reason());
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
        return purchaseReceiptService.confirm(LoginMember.id(jwt), storeId, purchaseOrderId, request, idempotencyKey);
    }

    // ---- 승인 발주 보내기 (#408) ----

    /** 보내기 상태: 보내기 전 · 보내는 중 · 접수 · 일부 접수 · 보내지 않음(사유) · 결과 확인 중. 승인 발주가 아니면 404 */
    @GetMapping("/{purchaseOrderId}/sending")
    public PurchaseOrderSendResponse sending(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long purchaseOrderId) {
        return purchaseOrderSendService.status(LoginMember.id(jwt), storeId, purchaseOrderId);
    }

    /** 다시 보내기: 다시 보내 볼 만한 실패(거래처 상품 확인 실패 등)만 같은 요청으로 다음 회차(1분 안)에 보낸다. 아니면 409 */
    @PostMapping("/{purchaseOrderId}/sending/retries")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PurchaseOrderSendResponse retrySending(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long purchaseOrderId) {
        return purchaseOrderSendService.retry(LoginMember.id(jwt), storeId, purchaseOrderId);
    }

    /** 다시 확인: 결과를 모르는 주문의 자동 확인을 처음부터 다시 한다. 확인 중이 아니면 409 */
    @PostMapping("/{purchaseOrderId}/sending/rechecks")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PurchaseOrderSendResponse recheckSending(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long purchaseOrderId) {
        return purchaseOrderSendService.recheck(LoginMember.id(jwt), storeId, purchaseOrderId);
    }

    /** 결과 정하기: 결과를 모르는 주문을 거래처에 확인한 결과로 끝낸다 (주문됨 → 발주 REQUESTED, 안 됨 → 발주 취소). 확인 중이 아니면 409 */
    @PostMapping("/{purchaseOrderId}/sending/resolution")
    public PurchaseOrderSendResponse resolveSending(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long purchaseOrderId,
                                                    @Valid @RequestBody PurchaseOrderSendResolveRequest request) {
        return purchaseOrderSendService.resolve(LoginMember.id(jwt), storeId, purchaseOrderId, request.ordered(), request.externalOrderRef());
    }
}
