package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 쿠폰 목표 코드 재분류 Flyway (V202612021600, #258). 새 DB 에는 옛 코드가 없어서, 옛 값을 넣은 뒤 같은 SQL 을 한 번 더 실행해 본다.
 * (SQL 은 조건에 맞는 행만 바꾸므로 다시 실행해도 결과가 같다)
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class CouponGoalMigrationTest {

    private static final Path MIGRATION = Path.of("src/main/resources/db/migration/V202612021600__reclassify_coupon_goal.sql");

    @Autowired JdbcTemplate jdbc;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;

    @Test
    void 옛_목표를_새_코드로_옮기고_옮길_수_없는_결정_전_제안은_만료한다() throws Exception {
        Long offPeak = store("OFF_PEAK_SALES");
        Long revisit = store("REVISIT");
        Long korean = store("한가한 시간대 매출");
        Long weekday = store("평일 매출");

        long pending = suggestion(offPeak, "PENDING", "OFF_PEAK_SALES");
        long needsFix = suggestion(offPeak, "NEEDS_FIX", "OFF_PEAK_SALES");
        long approved = suggestion(offPeak, "APPROVED", "OFF_PEAK_SALES");        // 승인된 기록은 그대로
        long newCustomer = suggestion(revisit, "ON_HOLD", "NEW_CUSTOMER");
        long rejected = suggestion(revisit, "REJECTED", "REVISIT");
        long koreanPending = suggestion(weekday, "PENDING", "평일 매출");

        jdbc.execute(Files.readString(MIGRATION));

        assertThat(goal(offPeak)).isEqualTo("SLOW_HOURS");
        assertThat(jdbc.queryForObject("SELECT coupon_settings -> 'goal' IS NULL OR jsonb_typeof(coupon_settings -> 'goal') = 'null' FROM store WHERE store_id = ?",
                Boolean.class, revisit)).isTrue();
        assertThat(jdbc.queryForObject("SELECT (coupon_settings ->> 'monthlyBudget')::int FROM store WHERE store_id = ?", Integer.class, revisit))
                .isEqualTo(100000);                                                // 다른 설정은 그대로
        assertThat(goal(korean)).isEqualTo("SLOW_HOURS");
        assertThat(goal(weekday)).isEqualTo("SLOW_DAYS");
        assertThat(payloadGoal(koreanPending)).isEqualTo("SLOW_DAYS");

        assertThat(payloadGoal(pending)).isEqualTo("SLOW_HOURS");
        assertThat(payloadGoal(needsFix)).isEqualTo("SLOW_HOURS");
        assertThat(payloadGoal(approved)).isEqualTo("OFF_PEAK_SALES");
        assertThat(status(newCustomer)).isEqualTo("EXPIRED");
        assertThat(payloadGoal(newCustomer)).isEqualTo("NEW_CUSTOMER");
        assertThat(status(rejected)).isEqualTo("REJECTED");
        Timestamp old = Timestamp.from(java.time.Instant.parse("2000-01-01T00:00:00Z"));
        for (long id : new long[]{pending, needsFix, newCustomer, koreanPending}) {
            assertThat(updatedAt("suggestion", "suggestion_id", id)).isAfter(old);
        }
        assertThat(updatedAt("suggestion", "suggestion_id", approved)).isEqualTo(old);
        assertThat(updatedAt("suggestion", "suggestion_id", rejected)).isEqualTo(old);
        for (long id : new long[]{offPeak, revisit, korean, weekday}) {
            assertThat(updatedAt("store", "store_id", id)).isAfter(old);
        }
        Timestamp first = updatedAt("suggestion", "suggestion_id", pending);
        jdbc.execute(Files.readString(MIGRATION));
        assertThat(updatedAt("suggestion", "suggestion_id", pending)).isEqualTo(first);
    }

    private Long store(String goal) {
        Long memberId = members.save(Member.create("g" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "01000000000")).getId();
        Long storeId = stores.save(Store.create(memberId, "%09d7".formatted(memberId), "목표카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        jdbc.update("UPDATE store SET coupon_settings = jsonb_build_object('goal', ?::text, 'monthlyBudget', 100000), updated_at = '2000-01-01T00:00:00Z' WHERE store_id = ?", goal, storeId);
        return storeId;
    }

    private long suggestion(Long storeId, String status, String goal) {
        return jdbc.queryForObject("""
                INSERT INTO suggestion (store_id, workflow_key, version, change_source, suggestion_type, urgency_level, priority, title,
                                        payload, evidence, status, business_date, updated_at)
                VALUES (?, ?, 1, 'AI_GENERATED', 'COUPON', 'NORMAL', 100, '쿠폰', jsonb_build_object('goal', ?::text, 'name', '쿠폰'), '{}'::jsonb, ?, current_date, '2000-01-01T00:00:00Z')
                RETURNING suggestion_id
                """, Long.class, storeId, "coupon:test:" + UUID.randomUUID(), goal, status);
    }

    private Timestamp updatedAt(String table, String key, long id) {
        return jdbc.queryForObject("SELECT updated_at FROM " + table + " WHERE " + key + " = ?", Timestamp.class, id);
    }

    private String goal(Long storeId) {
        return jdbc.queryForObject("SELECT coupon_settings ->> 'goal' FROM store WHERE store_id = ?", String.class, storeId);
    }

    private String payloadGoal(long suggestionId) {
        return jdbc.queryForObject("SELECT payload ->> 'goal' FROM suggestion WHERE suggestion_id = ?", String.class, suggestionId);
    }

    private String status(long suggestionId) {
        return jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, suggestionId);
    }
}
