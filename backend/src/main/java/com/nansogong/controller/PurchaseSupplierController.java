package com.nansogong.controller;

import com.nansogong.dto.PurchaseSupplierCreateRequest;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.dto.PurchaseSupplierUpdateRequest;
import com.nansogong.service.PurchaseSupplierService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 거래처 관리: 목록 · 상세 · 등록 · 수정 (#189). 삭제는 없다 (발주 · 품목이 참조한다) */
@RestController
@RequestMapping("/api/stores/{storeId}/suppliers")
@RequiredArgsConstructor
public class PurchaseSupplierController {

    private final PurchaseSupplierService purchaseSupplierService;

    /** 거래처 목록. ?name= 부분 검색. 기본은 이름순 */
    @GetMapping
    public Page<PurchaseSupplierResponse> suppliers(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                    @RequestParam(required = false) String name,
                                                    @RequestParam(required = false) String mallKey,
                                                    @PageableDefault(size = 20, sort = "name") Pageable pageable) {
        return purchaseSupplierService.getSuppliers(memberId(jwt), storeId, name, mallKey, pageable);
    }

    @GetMapping("/{supplierId}")
    public PurchaseSupplierResponse supplier(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                             @PathVariable Long supplierId) {
        return purchaseSupplierService.getSupplier(memberId(jwt), storeId, supplierId);
    }

    /** 거래처 등록. 같은 이름이 이미 있으면 409 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PurchaseSupplierResponse create(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                           @Valid @RequestBody PurchaseSupplierCreateRequest request) {
        return purchaseSupplierService.create(memberId(jwt), storeId, request);
    }

    /** 거래처 수정 (통째로 바꾼다, 비운 칸은 지운다) */
    @PutMapping("/{supplierId}")
    public PurchaseSupplierResponse update(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                           @PathVariable Long supplierId,
                                           @Valid @RequestBody PurchaseSupplierUpdateRequest request) {
        return purchaseSupplierService.update(memberId(jwt), storeId, supplierId, request);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
