package com.nansogong.repository;

import com.nansogong.model.RecipeVersion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RecipeVersionRepository extends JpaRepository<RecipeVersion, Long> {
    List<RecipeVersion> findByStoreIdAndMenuIdAndSavedAtGreaterThanEqualAndSavedAtLessThanEqualOrderBySavedAtAscIdAsc(
            Long storeId, Long menuId, Instant from, Instant to);

    Optional<RecipeVersion> findByIdAndStoreId(Long id, Long storeId);
}
