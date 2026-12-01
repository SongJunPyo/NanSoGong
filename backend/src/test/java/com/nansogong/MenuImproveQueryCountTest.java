package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.MenuImproveTargetService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 메뉴 개선 후보 계산의 쿼리 수 (#206, PR #188 리뷰 5): 메뉴 · 재료가 늘어도 원가 조회 쿼리가 메뉴 수에 비례해 늘지 않는다.
 * Hibernate 통계로 이 트랜잭션이 보낸 SQL 문 수를 센다. 통계는 세는 동안만 켠다 (설정 속성을 바꾸면 테스트 컨텍스트가 하나 더 뜬다).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuImproveQueryCountTest {

    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired MenuImproveTargetService targetService;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired EntityManagerFactory entityManagerFactory;

    Long storeId;
    int menuCount;

    @BeforeEach
    void setUp() {
        Long memberId = memberRepository.save(Member.create("q" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "쿼리카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        jdbc.update("INSERT INTO menu_category (store_id, name, menu_group) VALUES (?, '커피', 'DRINK')", storeId);
    }

    @Test
    void 메뉴가_늘어도_후보_계산_쿼리_수는_같다() {
        addMenus(2);
        long few = statementsForCandidates();
        addMenus(8);                                                                     // 메뉴 10개 · 재료 20개
        long many = statementsForCandidates();

        assertThat(targetService.candidatesOf(storeId).candidates()).hasSize(10);       // 모두 원가율 > 30% 후보
        assertThat(many).isEqualTo(few);
    }

    private long statementsForCandidates() {
        menuRepository.flush();
        entityManager.clear();                                                           // 앞에서 읽은 엔티티 캐시 없이 센다
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        stats.setStatisticsEnabled(true);
        try {
            targetService.candidatesOf(storeId);
            return stats.getPrepareStatementCount();
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    /** 메뉴마다 재료 두 개 (우유 300ml × 10원 + 시럽 10ml × 5원 = 3,050원, 판매가 4,000원 → 76.3%) */
    private void addMenus(int count) {
        for (int i = 0; i < count; i++) {
            menuCount++;
            Long menuId = menuRepository.save(Menu.create(storeId, "메뉴" + menuCount, "커피", new BigDecimal("4000"), MenuSource.MANUAL)).getId();
            recipe(menuId, item("우유" + menuCount, "10"), "300");
            recipe(menuId, item("시럽" + menuCount, "5"), "10");
        }
        menuRepository.flush();
    }

    private Long item(String name, String unitCost) {
        Long id = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', 'ML') RETURNING item_id",
                Long.class, storeId, name);
        jdbc.update("INSERT INTO item_cost (store_id, item_id, unit_cost, effective_from, source, created_at) VALUES (?, ?, ?, ?, 'MANUAL', now())",
                storeId, id, new BigDecimal(unitCost), Timestamp.from(Instant.now().minus(Duration.ofDays(60))));
        return id;
    }

    private void recipe(Long menuId, Long itemId, String quantity) {
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, ?, 'ALL', 'OWNER', ?)",
                storeId, menuId, itemId, new BigDecimal(quantity), Timestamp.from(Instant.now().minus(Duration.ofDays(60))));
    }
}
