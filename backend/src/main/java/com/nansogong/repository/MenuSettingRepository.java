package com.nansogong.repository;

import com.nansogong.model.MenuSetting;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MenuSettingRepository extends JpaRepository<MenuSetting, Long> {

    Optional<MenuSetting> findByStoreId(Long storeId);
}
