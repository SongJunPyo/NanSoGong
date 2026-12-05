package com.nansogong.service;

import com.nansogong.dto.InventoryReorderSettingRequest;
import com.nansogong.dto.InventoryReorderSettingResponse;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryReorderMode;
import com.nansogong.repository.InventoryItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 품목 부족 기준(발주 검토 기준) 설정 조회 · 저장 (#327, UF-09 ~ 11 · 구현-3-3 · 3-4).
 * 최종 기준(item.reorder_point): 직접 지정이면 그 수량, 자동이면 매일 산정한 자동 기준 (InventoryItem.changeReorderSetting).
 * 저장은 품목 행을 잠그고 바꾼다: 기준 산정(InventoryPolicyService)도 같은 행을 잠근 뒤 DB 의 지금 값으로 계산하므로 둘이 겹쳐도 직접 지정값이 덮어써지지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryReorderSettingService {

    private final StoreService storeService;
    private final InventoryItemRepository inventoryItemRepository;
    private final InventoryPolicyService inventoryPolicyService;

    /** 설정 조회. 다른 매장 403, 없거나 다른 매장 품목 404. 사용 중지 품목도 조회한다 */
    @Transactional(readOnly = true)
    public InventoryReorderSettingResponse getSetting(Long memberId, Long storeId, Long itemId) {
        storeService.checkOwner(memberId, storeId);
        return InventoryReorderSettingResponse.of(inventoryItemRepository.findByIdAndStoreId(itemId, storeId).orElseThrow(() -> notFound(itemId)));
    }

    /**
     * 설정 저장. MANUAL 이면 수량 필수 · AUTO 면 수량 없음 (어기면 400). 사용 중지 품목은 409.
     * 자동으로 저장할 때 직접 지정에서 돌아오거나, 여유 일수가 저장된 값 · 마지막 계산 근거와 다르거나, 하루 예상 사용량이 바뀌면 커밋 뒤 그 매장 기준을 다시 계산한다.
     * 주문 주기가 저장된 값 · 마지막 계산 근거와 다르거나, 직접 지정 수량이 바뀌면(자동 → 직접 지정 포함) 다시 계산한다 (목표 하한이 최종 기준을 쓴다).
     */
    @Transactional
    public InventoryReorderSettingResponse updateSetting(Long memberId, Long storeId, Long itemId, InventoryReorderSettingRequest request) {
        storeService.checkOwner(memberId, storeId);
        if (request.mode() == InventoryReorderMode.MANUAL && request.manualReorderPoint() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "직접 지정하려면 수량을 넣어 주세요");
        }
        if (request.mode() == InventoryReorderMode.AUTO && request.manualReorderPoint() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "자동 모드에서는 수량을 보내지 않습니다");
        }
        InventoryItem item = inventoryItemRepository.findByIdAndStoreIdForUpdate(itemId, storeId).orElseThrow(() -> notFound(itemId));
        if (!item.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "사용을 중지한 품목은 부족 기준을 바꿀 수 없습니다");
        }
        int orderCycleDays = request.orderCycleDays() == null ? item.getOrderCycleDays() : request.orderCycleDays();   // 안 보내면 그대로
        // 자동으로 저장할 때 여유 일수가 저장된 값이나 지금 근거(마지막 계산에 쓴 값)와 다르면 다시 계산한다.
        // 직접 지정 중에 여유 일수만 바꿔 두고 자동으로 돌아오는 경우도 잡는다
        // 하루 예상 사용량이 바뀌어도 다시 계산한다 (처음 시작하는 품목의 자동 기준이 이 값으로 정해진다)
        // 직접 지정에서 자동으로 돌아올 때는 늘 다시 계산한다: 직접 지정 중에 바꿔 둔 값은 저장값과 같아도 근거에는 아직 없다
        // 직접 지정 수량이 바뀌어도 다시 계산한다: 목표 하한(최종 기준 + 주문 주기 치)이 이 수량을 쓴다
        boolean autoChanged = request.mode() == InventoryReorderMode.AUTO
                && (item.getReorderMode() == InventoryReorderMode.MANUAL || item.getReorderBufferDays() != request.bufferDays()
                || !Integer.valueOf(request.bufferDays()).equals(basisBufferDays(item))
                || !sameQty(item.getExpectedDailyUse(), request.expectedDailyUse()));
        boolean manualChanged = request.mode() == InventoryReorderMode.MANUAL
                && (item.getReorderMode() != InventoryReorderMode.MANUAL || !sameQty(item.getManualReorderPoint(), request.manualReorderPoint()));
        boolean cycleChanged = item.getOrderCycleDays() != orderCycleDays || !reviewDaysMatch(item, orderCycleDays);
        boolean recalculate = autoChanged || manualChanged || cycleChanged;
        item.changeReorderSetting(request.mode(), request.bufferDays(), request.manualReorderPoint());
        item.changeExpectedDailyUse(request.expectedDailyUse());
        item.changeOrderCycleDays(orderCycleDays);
        inventoryItemRepository.flush();
        if (recalculate) {
            inventoryPolicyService.refreshAfterCommit(storeId);
        }
        log.info("품목 부족 기준 설정 storeId={} itemId={} mode={} bufferDays={} orderCycleDays={}", storeId, itemId, request.mode(), request.bufferDays(),
                orderCycleDays);
        return InventoryReorderSettingResponse.of(item);
    }

    /** 마지막 계산 근거의 여유 일수 (DB JSON 이라 숫자 타입이 섞인다). 없으면 null */
    private static Integer basisBufferDays(InventoryItem item) {
        Object value = item.getPolicyBasis() == null ? null : item.getPolicyBasis().get("bufferDays");
        return value instanceof Number n ? n.intValue() : null;
    }

    /**
     * 마지막 계산 근거의 주문 주기(reviewDays)가 이 값과 같은가. 근거에 목표 계산이 없으면(산정 전 · 목표 산정 실패) 같다고 본다:
     * 다시 계산해도 목표가 생기지 않으니 저장값이 같으면 계산하지 않는다
     */
    private static boolean reviewDaysMatch(InventoryItem item, int orderCycleDays) {
        Object value = item.getPolicyBasis() == null ? null : item.getPolicyBasis().get("reviewDays");
        return !(value instanceof Number n) || n.intValue() == orderCycleDays;
    }

    /** 수량이 같은가 (소수 자릿수 차이 무시, 둘 다 null 이면 같다) */
    private static boolean sameQty(java.math.BigDecimal a, java.math.BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static ResponseStatusException notFound(Long itemId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "품목을 찾을 수 없습니다: " + itemId);
    }
}
