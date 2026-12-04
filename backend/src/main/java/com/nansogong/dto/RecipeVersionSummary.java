package com.nansogong.dto;

import com.nansogong.model.MenuType;
import com.nansogong.model.RecipeVersion;

import java.time.Instant;

public record RecipeVersionSummary(Long versionId, Long menuId, MenuType target, Instant savedAt, Long suggestionId) {
    public static RecipeVersionSummary from(RecipeVersion version, MenuType target) {
        return new RecipeVersionSummary(version.getId(), version.getMenuId(), target,
                version.getSavedAt(), version.getSuggestionId());
    }
}
