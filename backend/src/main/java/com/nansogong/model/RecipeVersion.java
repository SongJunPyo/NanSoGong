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

import java.time.Instant;

/** 레시피 저장 한 번의 기록. 줄이 없는 옵션 저장도 남긴다. */
@Entity
@Table(name = "recipe_version")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RecipeVersion {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "recipe_version_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long menuId;

    @Column(nullable = false)
    private Instant savedAt;

    private Long suggestionId;

    public static RecipeVersion create(Long storeId, Long menuId, Instant savedAt, Long suggestionId) {
        RecipeVersion version = new RecipeVersion();
        version.storeId = storeId;
        version.menuId = menuId;
        version.savedAt = savedAt;
        version.suggestionId = suggestionId;
        return version;
    }
}
