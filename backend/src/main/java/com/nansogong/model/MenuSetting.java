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
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

/** 매장별 메뉴 설정 (menu_setting 표, 매장당 한 행). 지금은 신메뉴 추천 판매가에 쓰는 목표 원가율만 있다 */
@Entity
@Table(name = "menu_setting")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MenuSetting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "menu_setting_id")
    private Long id;

    @Column(nullable = false, unique = true)
    private Long storeId;

    @Column(nullable = false, precision = 5, scale = 2)
    private BigDecimal targetCostRate;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    public static MenuSetting create(Long storeId, BigDecimal targetCostRate) {
        MenuSetting setting = new MenuSetting();
        setting.storeId = storeId;
        setting.targetCostRate = targetCostRate;
        return setting;
    }

    public void changeTargetCostRate(BigDecimal targetCostRate) {
        this.targetCostRate = targetCostRate;
    }
}
