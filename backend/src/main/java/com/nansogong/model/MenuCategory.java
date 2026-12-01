package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

/**
 * 메뉴 카테고리 (menu_category 표). menu.category 이름의 상위 분류(음료 · 푸드)와 시즌 여부.
 * 메뉴와는 이름으로 이어진다 (POS 에서 들어온 메뉴는 등록되지 않은 카테고리 이름을 가질 수 있다).
 */
@Entity
@Table(name = "menu_category")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MenuCategory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "menu_category_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false, length = 50)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "menu_group", nullable = false, length = 10)
    private MenuGroup group;

    @Column(nullable = false)
    private boolean seasonal;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    public static MenuCategory create(Long storeId, String name, MenuGroup group, boolean seasonal) {
        MenuCategory category = new MenuCategory();
        category.storeId = storeId;
        category.name = name;
        category.group = group;
        category.seasonal = seasonal;
        return category;
    }
}
