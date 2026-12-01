package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

/** 메뉴 판매가 변경 기록 (menu_price_history 표). 앱에서 바꾼 것만 남는다. 한 번 쌓으면 고치지 않는다. */
@Entity
@Table(name = "menu_price_history")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MenuPriceHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "menu_price_history_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long menuId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal beforePrice;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal afterPrice;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant changedAt;

    public static MenuPriceHistory create(Long storeId, Long menuId, BigDecimal beforePrice, BigDecimal afterPrice) {
        MenuPriceHistory history = new MenuPriceHistory();
        history.storeId = storeId;
        history.menuId = menuId;
        history.beforePrice = beforePrice;
        history.afterPrice = afterPrice;
        return history;
    }
}
