package com.nansogong.dto;

import com.nansogong.model.MenuSize;
import com.nansogong.model.MenuTemperature;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * 메뉴 등록 · 수정 요청. 수정은 통째로 바꾼다 (비운 칸은 지운다).
 *
 * @param seasonStartMonth 시즌 카테고리 메뉴의 판매 시작 월 (1~12). 시즌 카테고리가 아니면 비운다
 * @param seasonEndMonth   판매 종료 월 (1~12). 시작 월보다 작으면 해를 넘긴다 (12월~4월)
 * @param sizes            판매 사이즈 (없으면 빈 목록). 같은 값은 한 번만 저장한다
 * @param temperatures     지원 온도 (없으면 빈 목록)
 * @param expectedDailySales 하루 예상 판매량 (개 · 잔, 1 ~ 100000). 예측 없는 신메뉴의 재고 부족 기준에 쓴다 (#327 후속). 비우면 지운다
 */
public record MenuRequest(
        @NotBlank @Size(max = 100) String name,
        @Size(max = 50) String category,
        @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal price,     // 판매가 > 0, DB DECIMAL(19,2)
        @Size(max = 50) String spec,             // 규격. 예: 톨, 1인분
        @Min(1) @Max(12) Integer seasonStartMonth,
        @Min(1) @Max(12) Integer seasonEndMonth,
        List<@NotNull MenuSize> sizes,
        List<@NotNull MenuTemperature> temperatures,
        @Positive @Max(100000) Integer expectedDailySales
) {
    /** 하루 예상 판매량 없이 */
    public MenuRequest(String name, String category, BigDecimal price, String spec, Integer seasonStartMonth, Integer seasonEndMonth,
                       List<MenuSize> sizes, List<MenuTemperature> temperatures) {
        this(name, category, price, spec, seasonStartMonth, seasonEndMonth, sizes, temperatures, null);
    }

    /** 시즌 · 사이즈 · 온도 없이 (POS 메뉴 수정 등) */
    public MenuRequest(String name, String category, BigDecimal price, String spec) {
        this(name, category, price, spec, null, null, List.of(), List.of());
    }
}
