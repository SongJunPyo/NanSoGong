package com.nansogong.repository;

import com.nansogong.model.MenuPriceHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface MenuPriceHistoryRepository extends JpaRepository<MenuPriceHistory, Long> {

    /** 메뉴들의 가격 변경 기록 (최근 것부터) */
    List<MenuPriceHistory> findByMenuIdInOrderByChangedAtDescIdDesc(Collection<Long> menuIds);
}
