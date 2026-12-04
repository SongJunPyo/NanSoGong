package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 토스플레이스 웹훅 처리 2단계 (#353). 서명 · 중복 확인은 {@link IntegrationWebhookService} 가 끝냈다.
 * <ul>
 *   <li>앱 설치 → 사업자번호가 같은 매장에 연결 (+ POS 메뉴 한 번 불러오기). 앱 삭제 → 그 가맹점 연동 해제</li>
 *   <li>카탈로그(상품 · 분류 · 옵션) → 그 연동의 POS 메뉴 다시 불러오기</li>
 *   <li>주문 완료 · 취소 → 그 주문을 조회해 판매로 저장</li>
 * </ul>
 * 모두 두 번 해도 결과가 같다 (중복 표시가 Redis 라 드물게 다시 처리될 수 있다). 실패하면 예외를 그대로 던져 토스가 다시 보내게 한다.
 * 연결하지 않은 가맹점 · 모르는 이벤트는 건너뛴다. 본문 값(사업자번호 · 전화번호 등)은 저장 · 로그하지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationWebhookHandler {

    private final IntegrationService integrationService;
    private final PosMenuMappingService menuMappingService;
    private final PosSalesSyncService salesSyncService;

    /** @param merchantId 본문 merchantId (숫자). 없으면 null */
    public void handle(String type, String merchantId, JsonNode event) {
        if (merchantId == null) return;
        JsonNode data = event.path("data");
        switch (type) {
            case "app.installation.created.v1" -> installed(merchantId, data);
            case "app.installation.deleted.v1" -> {
                boolean done = integrationService.disconnectTossPlaceByMerchant(merchantId);
                log.info("토스 앱 삭제 웹훅: merchantId={} 해제={}", merchantId, done);
            }
            case "catalog.item.created.v1", "catalog.item.updated.v1", "catalog.item.deleted.v1",
                 "catalog.category.created.v1", "catalog.category.updated.v1", "catalog.category.deleted.v1",
                 "catalog.option.created.v1", "catalog.option.updated.v1", "catalog.option.deleted.v1" ->
                    integrationService.findActiveTossPlace(merchantId).ifPresent(ref ->
                            menuMappingService.syncWithoutOwnerCheck(ref.storeId(), ref.integrationId()));
            case "order.order.completed.v1", "order.order.cancelled.v1" -> {
                String orderId = data.path("orderId").isString() ? data.path("orderId").asString() : "";
                if (orderId.isBlank()) {
                    log.warn("토스 주문 웹훅에 orderId 가 없어 건너뜀: type={} merchantId={}", type, merchantId);
                    return;
                }
                integrationService.findActiveTossPlace(merchantId).ifPresent(ref ->
                        salesSyncService.syncOrder(ref.storeId(), ref.integrationId(), orderId));
            }
            default -> { }   // 처리하지 않는 이벤트 (매장 정보 · 다른 주문 단계 · 결제 등)
        }
    }

    private void installed(String merchantId, JsonNode data) {
        JsonNode merchant = data.path("merchant");
        if (!merchantId.equals(merchant.path("id").asString(""))) {
            log.warn("토스 앱 설치 웹훅의 가맹점 ID 가 맞지 않아 건너뜀: merchantId={}", merchantId);
            return;
        }
        String businessNumber = IntegrationTossPlaceClient.businessNumber(merchant.get("businessNumber"));
        boolean connected = integrationService.connectTossPlaceFromInstall(merchantId, businessNumber).isPresent();
        log.info("토스 앱 설치 웹훅: merchantId={} 연결={}", merchantId, connected);
    }
}
