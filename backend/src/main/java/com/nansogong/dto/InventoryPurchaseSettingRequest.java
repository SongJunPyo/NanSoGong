package com.nansogong.dto;

import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.InventoryPurchaseConfig.StorageType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * 품목 구매 설정 저장 요청 (#189). 보낸 값으로 통째로 바꾼다 (PUT): 비운 칸은 지워진다.
 *
 * @param defaultSupplierId 주 거래처. 이 매장 거래처여야 한다 (아니면 400). 비우면 주 거래처를 지운다
 * @param purchaseConfig    구매 설정. 비우거나 모든 칸이 비었으면 지운다.
 *                          지정 상품(코드 · 주소 · 옵션)은 주 거래처가 있어야 한다 (없으면 400)
 */
public record InventoryPurchaseSettingRequest(
        Long defaultSupplierId,
        @Valid PurchaseConfig purchaseConfig
) {
    /** 칸의 뜻은 {@link InventoryPurchaseConfig}. 문자열은 앞뒤 공백을 지우고, 빈 문자열 · 빈 목록은 비운 것으로 본다 */
    @Schema(name = "InventoryPurchaseConfigRequest")   // Swagger 이름 (다른 DTO 의 PurchaseConfig 와 겹치지 않게)
    public record PurchaseConfig(
            @Size(max = 100) String productRef,
            @Size(max = 500) @Pattern(regexp = "(?i)\\s*(https?://\\S+)?\\s*") String productUrl,
            @Size(max = 100) String optionId,
            @Size(max = 100) String searchKeyword,
            @PositiveOrZero @Digits(integer = 15, fraction = 4) BigDecimal maxUnitPrice,
            @DecimalMin("0") @DecimalMax("1") @Digits(integer = 1, fraction = 4) BigDecimal allowedPriceIncreaseRate,
            @Valid Substitutes substitutes
    ) {
        /** 저장할 모양으로 바꾼다. 모든 칸이 비었으면 null */
        public InventoryPurchaseConfig toModel() {
            InventoryPurchaseConfig.Substitutes subs = substitutes == null ? null : substitutes.toModel();
            InventoryPurchaseConfig config = new InventoryPurchaseConfig(strip(productRef), strip(productUrl), strip(optionId),
                    strip(searchKeyword), maxUnitPrice, allowedPriceIncreaseRate, subs);
            return config.hasProduct() || config.searchKeyword() != null || maxUnitPrice != null
                    || allowedPriceIncreaseRate != null || subs != null ? config : null;
        }
    }

    /** 대체 허용 조건. 같은 값은 한 번만 남긴다 */
    @Schema(name = "InventoryPurchaseSubstitutesRequest")
    public record Substitutes(
            @Size(max = 20) List<@NotBlank @Size(max = 50) String> brands,
            @Size(max = 20) List<@NotBlank @Size(max = 50) String> specs,
            @Size(max = 3) List<@NotNull StorageType> storageTypes
    ) {
        /** 모든 목록이 비었으면 null */
        InventoryPurchaseConfig.Substitutes toModel() {
            List<String> b = strings(brands);
            List<String> s = strings(specs);
            List<StorageType> t = storageTypes == null || storageTypes.isEmpty()
                    ? null : storageTypes.stream().distinct().toList();
            return b == null && s == null && t == null ? null : new InventoryPurchaseConfig.Substitutes(b, s, t);
        }
    }

    private static String strip(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static List<String> strings(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.stream().map(String::strip).distinct().toList();
    }
}
