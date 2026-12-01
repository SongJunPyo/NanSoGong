package com.nansogong;

import com.nansogong.dto.SalesPeriodItem;
import com.nansogong.model.Member;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 기간 판매 항목 조회 (SalesOrderItemRepository.findPeriodItems, #140): 원가율 · 비용 구성이 원가 대상을 고를 때 쓴다.
 * 실제 DB(Testcontainers)에 판매를 SQL 로 넣고 확인한다.
 *
 * 판매 (한국 시간)
 *   10-31 23:59 Z: 경계 밖 (전날)
 *   11-01 00:00 A: 2잔, DONE                   → 기간 첫날
 *   11-02 10:00 B: 3잔 중 1 취소, NEEDS_FIX · 1잔 PENDING (한 주문 두 줄)
 *   11-02 13:00 C: 1잔 전부 취소, 취소는 11-05 에 들어옴, DONE → 원래 영업일 11-02 에 남는다
 *   11-03 23:59 D: 4잔, SKIPPED                → 기간 마지막 날 자정 직전
 *   11-04 00:00 E: 기간 밖 (다음 날)
 *   다른 매장의 11-02 판매는 섞이지 않는다
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesPeriodItemQueryTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final LocalDate FROM = LocalDate.of(2026, 11, 1);
    private static final LocalDate TO = LocalDate.of(2026, 11, 3);

    @Autowired SalesOrderItemRepository salesOrderItemRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired JdbcTemplate jdbc;

    Long storeId, posId;
    Long a, b1, b2, c, d;

    @BeforeEach
    void setUp() {
        storeId = newStore(newMember(), 1);
        posId = newPos(storeId);

        order(storeId, posId, "Z", "2026-10-31T23:59:00+09:00", null, line(1, 0, "DONE"));
        a = order(storeId, posId, "A", "2026-11-01T00:00:00+09:00", null, line(2, 0, "DONE")).get(0);
        List<Long> b = order(storeId, posId, "B", "2026-11-02T10:00:00+09:00", null,
                line(3, 1, "NEEDS_FIX"), line(1, 0, "PENDING"));
        b1 = b.get(0);
        b2 = b.get(1);
        c = order(storeId, posId, "C", "2026-11-02T13:00:00+09:00", "2026-11-05T09:00:00+09:00", line(1, 1, "DONE")).get(0);
        d = order(storeId, posId, "D", "2026-11-03T23:59:00+09:00", null, line(4, 0, "SKIPPED")).get(0);
        order(storeId, posId, "E", "2026-11-04T00:00:00+09:00", null, line(1, 0, "DONE"));

        Long otherStore = newStore(newMember(), 2);
        order(otherStore, newPos(otherStore), "X", "2026-11-02T10:00:00+09:00", null, line(9, 0, "DONE"));
    }

    @Test
    void 영업일_기간의_판매_항목을_양_끝_포함해_번호_순으로_준다() {
        List<SalesPeriodItem> items = salesOrderItemRepository.findPeriodItems(storeId, FROM, TO);

        assertThat(items).extracting(SalesPeriodItem::salesOrderItemId).containsExactly(a, b1, b2, c, d);
        assertThat(items.get(0).businessDate()).isEqualTo(FROM);                       // 자정 정각은 그날
        assertThat(items.get(4).businessDate()).isEqualTo(TO);                         // 자정 직전은 그날
    }

    @Test
    void 수량_취소_수량_차감_상태를_그대로_준다() {
        List<SalesPeriodItem> items = salesOrderItemRepository.findPeriodItems(storeId, FROM, TO);

        SalesPeriodItem needsFix = items.get(1);
        assertThat(needsFix.quantity()).isEqualTo(3);
        assertThat(needsFix.canceledQuantity()).isEqualTo(1);
        assertThat(needsFix.netQuantity()).isEqualTo(2);
        assertThat(needsFix.deductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(items).extracting(SalesPeriodItem::deductStatus).containsExactly(
                SalesDeductStatus.DONE, SalesDeductStatus.NEEDS_FIX, SalesDeductStatus.PENDING,
                SalesDeductStatus.DONE, SalesDeductStatus.SKIPPED);
    }

    @Test
    void 나중에_들어온_전부_취소도_원래_영업일에_남는다() {
        // C 는 11-02 판매, 취소는 11-05 → 11-02 에 남아 있고 남은 수량 0
        SalesPeriodItem canceled = salesOrderItemRepository.findPeriodItems(storeId, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 2))
                .stream().filter(i -> i.salesOrderItemId().equals(c)).findFirst().orElseThrow();

        assertThat(canceled.businessDate()).isEqualTo(LocalDate.of(2026, 11, 2));
        assertThat(canceled.netQuantity()).isZero();
        assertThat(salesOrderItemRepository.findPeriodItems(storeId, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 11, 5))).isEmpty();
    }

    @Test
    void 다른_매장과_판매_없는_기간은_빈_목록() {
        assertThat(salesOrderItemRepository.findPeriodItems(storeId, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31))).isEmpty();
        assertThat(salesOrderItemRepository.findPeriodItems(newStore(newMember(), 3), FROM, TO)).isEmpty();
    }

    // ------------------------------------------------------------------ 데이터

    private record Line(int quantity, int canceled, String deductStatus) {}

    private static Line line(int quantity, int canceled, String deductStatus) {
        return new Line(quantity, canceled, deductStatus);
    }

    /** 주문 1건과 줄들 (단가 1000). 영업일은 주문 시각의 한국 날짜. 줄 번호 순으로 항목 번호를 돌려준다 */
    private List<Long> order(Long store, Long integrationId, String externalId, String orderedAt, String canceledAt, Line... lines) {
        OffsetDateTime ordered = OffsetDateTime.parse(orderedAt);
        BigDecimal total = BigDecimal.ZERO;
        for (Line l : lines) {
            total = total.add(BigDecimal.valueOf(1000L * l.quantity()));
        }
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                         discount_amount, status, canceled_at, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?, ?, '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, store, integrationId, externalId, Timestamp.from(ordered.toInstant()),
                Date.valueOf(ordered.atZoneSameInstant(KST).toLocalDate()), total,
                canceledAt == null ? "COMPLETED" : "CANCELED",
                canceledAt == null ? null : Timestamp.from(OffsetDateTime.parse(canceledAt).toInstant()),
                Timestamp.from(ordered.toInstant()));
        return IntStream.range(0, lines.length).mapToObj(i -> {
            Line l = lines[i];
            return jdbc.queryForObject("""
                    INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name, quantity, canceled_quantity,
                                                  unit_price, discount_amount, amount, deduct_status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 1000, 0, ?, ?) RETURNING sales_order_item_id
                    """, Long.class, store, orderId, i + 1, "M" + i, "메뉴" + i, l.quantity(), l.canceled(),
                    BigDecimal.valueOf(1000L * l.quantity()), l.deductStatus());
        }).toList();
    }

    private Long newPos(Long store) {
        return jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', ?, ?) RETURNING integration_id
                """, Long.class, store, "TP-" + UUID.randomUUID(),
                Timestamp.from(OffsetDateTime.parse("2026-01-01T00:00:00+09:00").toInstant()),
                Timestamp.from(OffsetDateTime.parse("2026-11-30T00:00:00+09:00").toInstant()));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long ownerId, int seq) {
        return storeRepository.save(Store.create(ownerId, "%09d%d".formatted(ownerId, seq), "원가카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }
}
