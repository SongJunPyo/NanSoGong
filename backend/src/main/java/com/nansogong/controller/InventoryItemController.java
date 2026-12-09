package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.InventoryItemCreateRequest;
import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.InventoryItemUpdateRequest;
import com.nansogong.dto.InventoryPurchaseSettingRequest;
import com.nansogong.dto.InventoryPurchaseSettingResponse;
import com.nansogong.dto.InventoryReorderSettingRequest;
import com.nansogong.dto.InventoryReorderSettingResponse;
import com.nansogong.service.InventoryItemService;
import com.nansogong.service.InventoryReorderSettingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 재고 품목 (구현-3-1, UF-09). 삭제 대신 사용 중지 · 다시 사용이 있다 */
@RestController
@RequestMapping("/api/stores/{storeId}/inventory-items")
@RequiredArgsConstructor
public class InventoryItemController {

    private final InventoryItemService inventoryItemService;
    private final InventoryReorderSettingService inventoryReorderSettingService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InventoryItemResponse create(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @Valid @RequestBody InventoryItemCreateRequest request) {
        return inventoryItemService.create(LoginMember.id(jwt), storeId, request);
    }

    /** 목록. ?name=원두 (부분 검색), ?active=true (사용 중만) · false (중지만) · 생략 (전체) */
    @GetMapping
    public Page<InventoryItemResponse> items(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                             @RequestParam(required = false) String name,
                                             @RequestParam(required = false) Boolean active,
                                             @PageableDefault(size = 20, sort = "name") Pageable pageable) {
        return inventoryItemService.getItems(LoginMember.id(jwt), storeId, name, active, pageable);
    }

    @GetMapping("/{itemId}")
    public InventoryItemResponse item(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                      @PathVariable Long itemId) {
        return inventoryItemService.getItem(LoginMember.id(jwt), storeId, itemId);
    }

    /** 수정 (관리 단위는 바꿀 수 없다) */
    @PutMapping("/{itemId}")
    public InventoryItemResponse update(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @PathVariable Long itemId,
                                        @Valid @RequestBody InventoryItemUpdateRequest request) {
        return inventoryItemService.update(LoginMember.id(jwt), storeId, itemId, request);
    }

    /** 품목 구매 설정: 주 거래처 · 이름 · 주문 방식 · 배송 기간 + 구매 설정 (#189) */
    @GetMapping("/{itemId}/purchase-setting")
    public InventoryPurchaseSettingResponse purchaseSetting(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                            @PathVariable Long itemId) {
        return inventoryItemService.getPurchaseSetting(LoginMember.id(jwt), storeId, itemId);
    }

    /** 품목 구매 설정 저장 (통째로 바꾼다, 비운 칸은 지운다) */
    @PutMapping("/{itemId}/purchase-setting")
    public InventoryPurchaseSettingResponse updatePurchaseSetting(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                                  @PathVariable Long itemId,
                                                                  @Valid @RequestBody InventoryPurchaseSettingRequest request) {
        return inventoryItemService.updatePurchaseSetting(LoginMember.id(jwt), storeId, itemId, request);
    }

    /** 품목 부족 기준(발주 검토 기준) 설정: 자동 / 직접 지정 · 여유 일수 · 자동 기준과 근거 (#327) */
    @GetMapping("/{itemId}/reorder-setting")
    public InventoryReorderSettingResponse reorderSetting(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                          @PathVariable Long itemId) {
        return inventoryReorderSettingService.getSetting(LoginMember.id(jwt), storeId, itemId);
    }

    /** 품목 부족 기준 설정 저장 (통째로 바꾼다). 직접 지정 수량은 관리 단위 */
    @PutMapping("/{itemId}/reorder-setting")
    public InventoryReorderSettingResponse updateReorderSetting(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                                @PathVariable Long itemId,
                                                                @Valid @RequestBody InventoryReorderSettingRequest request) {
        return inventoryReorderSettingService.updateSetting(LoginMember.id(jwt), storeId, itemId, request);
    }

    /** 사용 중지 */
    @PatchMapping("/{itemId}/deactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deactivate(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long itemId) {
        inventoryItemService.deactivate(LoginMember.id(jwt), storeId, itemId);
    }

    /** 다시 사용 (사용 중지 되돌리기). 같은 이름의 사용 중 품목이 있으면 409 */
    @PatchMapping("/{itemId}/reactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reactivate(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long itemId) {
        inventoryItemService.reactivate(LoginMember.id(jwt), storeId, itemId);
    }
}
