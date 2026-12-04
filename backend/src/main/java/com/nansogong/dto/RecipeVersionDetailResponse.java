package com.nansogong.dto;

import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeVersion;

import java.math.BigDecimal;
import java.util.List;

public record RecipeVersionDetailResponse(Long versionId, Long suggestionId, List<Line> items) {
    public static RecipeVersionDetailResponse from(RecipeVersion version, List<RecipeItem> items) {
        return new RecipeVersionDetailResponse(version.getId(), version.getSuggestionId(),
                items.stream().map(Line::from).toList());
    }

    public record Line(Long itemId, BigDecimal quantity, RecipeAppliesTo appliesTo) {
        public static Line from(RecipeItem item) {
            return new Line(item.getItemId(), item.getQuantity(), item.getAppliesTo());
        }
    }
}
