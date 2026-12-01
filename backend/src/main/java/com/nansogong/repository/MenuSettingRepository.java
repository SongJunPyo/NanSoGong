package com.nansogong.repository;

import com.nansogong.model.MenuSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;

import java.util.Optional;

public interface MenuSettingRepository extends JpaRepository<MenuSetting, Long> {

    Optional<MenuSetting> findByStoreId(Long storeId);

    /** 목표 원가율 저장: 없으면 넣고 있으면 바꾼다. 첫 저장을 동시에 해도 store_id UNIQUE 충돌이 나지 않는다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            INSERT INTO menu_setting (store_id, target_cost_rate) VALUES (:storeId, :rate)
            ON CONFLICT (store_id) DO UPDATE SET target_cost_rate = EXCLUDED.target_cost_rate, updated_at = now()
            """, nativeQuery = true)
    void upsert(@Param("storeId") Long storeId, @Param("rate") BigDecimal rate);

    /** 그룹별 목표 원가율 저장 (#185): 세 칸을 받은 값으로 바꾼다 (null 이면 비운다). 기본 목표 원가율은 그대로 둔다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            INSERT INTO menu_setting (store_id, drink_cost_rate, milk_drink_cost_rate, dessert_cost_rate)
            VALUES (:storeId, :drink, :milkDrink, :dessert)
            ON CONFLICT (store_id) DO UPDATE SET drink_cost_rate = EXCLUDED.drink_cost_rate,
                milk_drink_cost_rate = EXCLUDED.milk_drink_cost_rate, dessert_cost_rate = EXCLUDED.dessert_cost_rate, updated_at = now()
            """, nativeQuery = true)
    void upsertGroupRates(@Param("storeId") Long storeId, @Param("drink") BigDecimal drink,
                          @Param("milkDrink") BigDecimal milkDrink, @Param("dessert") BigDecimal dessert);
}
