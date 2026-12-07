package com.nansogong.repository;

import com.nansogong.model.SalesOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface SalesOrderRepository extends JpaRepository<SalesOrder, Long> {

    /** 같은 POS 연동에서 같은 주문번호로 이미 저장한 주문 (재수신 확인용) */
    Optional<SalesOrder> findByIntegrationIdAndExternalOrderId(Long integrationId, String externalOrderId);

    /**
     * 재수신 반영용: 주문 행을 잠그고 읽는다. 같은 주문의 취소가 동시에 두 번 와도 차례로 반영해서
     * 늦게 끝난 쪽이 더 작은 취소 수량으로 덮어쓰지 않게 한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from SalesOrder o where o.integrationId = :integrationId and o.externalOrderId = :externalOrderId")
    Optional<SalesOrder> findForUpdate(@Param("integrationId") Long integrationId, @Param("externalOrderId") String externalOrderId);

    /**
     * 재고 차감용: 주문 행을 잠그고 읽는다. 재수신(취소 반영)도 같은 행을 잠그므로,
     * 차감하는 동안 취소 수량이 바뀌어 차감 수량과 환원 기준이 어긋나지 않는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from SalesOrder o where o.id = :id")
    Optional<SalesOrder> findByIdForUpdate(@Param("id") Long id);

    // ---- 매출 조회 (docs/rules/domain.md 매출 집계, #52) ----
    // 매출액 = 줄 금액 × 남은 수량 비율 (취소 수량만큼 뺀다). 반올림하지 않은 합계를 돌려주고, 원 단위 반올림은 서비스가 한다.
    // 주문 건수 = 남은 수량이 있는 줄이 하나라도 있는 주문 (모든 줄이 전부 취소된 주문은 빼고, 부분 취소 주문은 센다).

    /** 판매 유형도 줄 개수가 아닌 주문 수다. 전부 취소된 주문은 제외한다. */
    @Query(value = """
            SELECT so.order_type AS "orderType", COUNT(*) AS "orderCount"
            FROM sales_order so
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to AND so.ordered_at <= :asOf
              AND EXISTS (SELECT 1 FROM sales_order_item i
                          WHERE i.sales_order_id = so.sales_order_id AND i.store_id = :storeId
                            AND i.quantity > (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE i.canceled_quantity END))
            GROUP BY so.order_type
            """, nativeQuery = true)
    List<OrderTypeCount> countByOrderType(@Param("storeId") Long storeId, @Param("from") LocalDate from,
                                        @Param("to") LocalDate to, @Param("asOf") Instant asOf);

    interface OrderTypeCount {
        String getOrderType();
        long getOrderCount();
    }

    /** 영업일(business_date)별 합계. 판매가 한 건이라도 있는 날만 나온다 (전부 취소된 날 포함) */
    @Query(value = """
            SELECT to_char(so.business_date, 'YYYY-MM-DD') AS "bucket",
                   SUM(soi.amount * (soi.quantity - (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) / soi.quantity) AS "salesAmount",
                   SUM(soi.amount) AS "grossAmount",
                   SUM(soi.discount_amount * (soi.quantity - (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) / soi.quantity) AS "discountAmount",
                   COUNT(DISTINCT so.sales_order_id) FILTER (WHERE soi.quantity > (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) AS "orderCount"
            FROM sales_order so
            JOIN sales_order_item soi ON soi.sales_order_id = so.sales_order_id
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to AND so.ordered_at <= :asOf
            GROUP BY so.business_date
            """, nativeQuery = true)
    List<SalesSum> sumByBusinessDate(@Param("storeId") Long storeId, @Param("from") LocalDate from, @Param("to") LocalDate to, @Param("asOf") Instant asOf);

    /** 홈 동시간 비교: 주문 발생 마감과 취소 반영 기준 시각을 별도로 적용한다. */
    @Query(value = """
            SELECT to_char(so.business_date, 'YYYY-MM-DD') AS "bucket",
                   SUM(soi.amount * (soi.quantity - (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) / soi.quantity) AS "salesAmount",
                   SUM(soi.amount) AS "grossAmount",
                   SUM(soi.discount_amount * (soi.quantity - (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) / soi.quantity) AS "discountAmount",
                   COUNT(DISTINCT so.sales_order_id) FILTER (WHERE soi.quantity > (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) AS "orderCount"
            FROM sales_order so
            JOIN sales_order_item soi ON soi.sales_order_id = so.sales_order_id AND soi.store_id = :storeId
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to
              AND so.ordered_at <= :orderedThrough AND so.ordered_at <= :asOf
            GROUP BY so.business_date
            """, nativeQuery = true)
    List<SalesSum> sumByBusinessDateUntil(@Param("storeId") Long storeId, @Param("from") LocalDate from,
                                        @Param("to") LocalDate to, @Param("asOf") Instant asOf,
                                        @Param("orderedThrough") Instant orderedThrough);

    /** 기간(영업일) 판매를 주문 시각의 한국 시간 시(0 ~ 23)별로 묶은 합계. 판매가 있는 시간만 나온다 */
    @Query(value = """
            SELECT to_char(so.ordered_at AT TIME ZONE 'Asia/Seoul', 'HH24') AS "bucket",
                   SUM(soi.amount * (soi.quantity - (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) / soi.quantity) AS "salesAmount",
                   SUM(soi.amount) AS "grossAmount",
                   SUM(soi.discount_amount * (soi.quantity - (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) / soi.quantity) AS "discountAmount",
                   COUNT(DISTINCT so.sales_order_id) FILTER (WHERE soi.quantity > (CASE WHEN so.canceled_at > :asOf THEN 0 ELSE soi.canceled_quantity END)) AS "orderCount"
            FROM sales_order so
            JOIN sales_order_item soi ON soi.sales_order_id = so.sales_order_id
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to AND so.ordered_at <= :asOf
            GROUP BY 1
            """, nativeQuery = true)
    List<SalesSum> sumByKoreanHour(@Param("storeId") Long storeId, @Param("from") LocalDate from, @Param("to") LocalDate to, @Param("asOf") Instant asOf);

    /** 주문 영업일의 수신된 결제 기록. 판매 줄을 조인하지 않아 결제 금액을 중복 집계하지 않는다. */
    @Query(value = """
            SELECT p.method AS "method",
                   COALESCE(SUM(p.amount) FILTER (WHERE p.status = 'APPROVED' OR (p.status = 'CANCELED' AND p.canceled_at > :asOf)), 0) AS "approvedAmount",
                   COALESCE(SUM(p.amount) FILTER (WHERE p.status = 'CANCELED' AND p.canceled_at <= :asOf), 0) AS "canceledAmount",
                   COUNT(*) FILTER (WHERE p.status = 'APPROVED' OR (p.status = 'CANCELED' AND p.canceled_at > :asOf)) AS "approvedCount",
                   COUNT(*) FILTER (WHERE p.status = 'CANCELED' AND p.canceled_at <= :asOf) AS "canceledCount"
            FROM sales_payment p
            JOIN sales_order so ON so.sales_order_id = p.sales_order_id
            WHERE so.store_id = :storeId AND p.store_id = :storeId AND so.business_date = :date
              AND so.ordered_at <= :asOf AND (p.approved_at IS NULL OR p.approved_at <= :asOf)
            GROUP BY p.method ORDER BY p.method
            """, nativeQuery = true)
    List<PaymentSum> sumPaymentsByMethod(@Param("storeId") Long storeId, @Param("date") LocalDate date,
                                       @Param("asOf") Instant asOf);

    interface PaymentSum {
        String getMethod();
        BigDecimal getApprovedAmount();
        BigDecimal getCanceledAmount();
        long getApprovedCount();
        long getCanceledCount();
    }

    /**
     * 원 주문 영업일 기준 결제 합계. 판매 항목을 조인하지 않아 분할 결제를 중복 합산하지 않는다.
     * 주문이 있어도 결제 기록이 없을 수 있으므로, 수신된 주문 수와 불완전 기록도 함께 반환한다.
     */
    @Query(value = """
            SELECT COUNT(DISTINCT so.sales_order_id) AS "orderCount",
                   COUNT(DISTINCT p.sales_order_id) AS "coveredOrderCount",
                   COUNT(p.sales_payment_id) AS "recordCount",
                   COALESCE(SUM(p.amount) FILTER (WHERE (p.status = 'APPROVED' OR (p.status = 'CANCELED' AND p.canceled_at > :asOf))), 0) AS "paymentAmount",
                   COALESCE(SUM(p.amount) FILTER (WHERE p.status = 'CANCELED' AND p.canceled_at <= :asOf), 0) AS "refundAmount",
                   COUNT(*) FILTER (WHERE p.amount < 0
                       OR (p.status = 'CANCELED' AND (p.canceled_at IS NULL OR p.canceled_at < p.approved_at))
                       OR ((so.canceled_at IS NULL OR so.canceled_at <= :asOf)
                           AND (so.status = 'PARTIALLY_REFUNDED'
                               OR (so.status = 'REFUNDED' AND p.status = 'APPROVED')))) AS "unverifiedCount"
            FROM sales_order so
            LEFT JOIN sales_payment p ON p.sales_order_id = so.sales_order_id AND p.store_id = :storeId AND (p.approved_at IS NULL OR p.approved_at <= :asOf)
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to AND so.ordered_at <= :asOf
            """, nativeQuery = true)
    PeriodPaymentSum sumPaymentsByPeriod(@Param("storeId") Long storeId, @Param("from") LocalDate from,
                                        @Param("to") LocalDate to, @Param("asOf") Instant asOf);

    interface PeriodPaymentSum {
        long getOrderCount();
        long getCoveredOrderCount();
        long getRecordCount();
        BigDecimal getPaymentAmount();
        BigDecimal getRefundAmount();
        long getUnverifiedCount();
    }

    /**
     * 기간(영업일) 판매 중 주문 · 판매 줄이 마지막으로 바뀐 시각 (#247 매출 분석 자료 기준 시각).
     * 새 판매 · 늦게 들어온 취소 · 재고 차감 상태 변경이 모두 updated_at 을 바꾼다. 판매가 없으면 null
     */
    @Query(value = """
            SELECT GREATEST(MAX(so.updated_at), MAX(soi.updated_at))
            FROM sales_order so
            LEFT JOIN sales_order_item soi ON soi.sales_order_id = so.sales_order_id
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to
            """, nativeQuery = true)
    Instant findLastChangedAt(@Param("storeId") Long storeId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 매장의 첫 판매 영업일 (받은 범위의 시작). 판매가 없으면 null */
    @Query(value = "SELECT to_char(MIN(business_date), 'YYYY-MM-DD') FROM sales_order WHERE store_id = :storeId", nativeQuery = true)
    String findFirstBusinessDate(@Param("storeId") Long storeId);

    /**
     * 기간(영업일) 판매를 (POS 연동, POS 메뉴 코드)별로 묶은 판매량 · 매출 (반올림 전, #116 메뉴 분석).
     * 판매량 = Σ(quantity − canceled_quantity), 매출은 줄 기준 순매출 (domain.md 매출 집계 1). 옵션은 줄 안(options)이라 따로 세지 않는다.
     * posName 은 그 코드의 가장 최근 판매 줄 이름. 판매가 있는 코드만 나온다
     */
    @Query(value = """
            SELECT so.integration_id AS "integrationId", soi.pos_menu_code AS "posMenuCode",
                   (array_agg(soi.menu_name ORDER BY so.ordered_at DESC, soi.sales_order_item_id DESC))[1] AS "posName",
                   SUM(soi.quantity - soi.canceled_quantity) AS "quantity",
                   SUM(soi.amount * (soi.quantity - soi.canceled_quantity) / soi.quantity) AS "salesAmount"
            FROM sales_order so
            JOIN sales_order_item soi ON soi.sales_order_id = so.sales_order_id
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to
            GROUP BY so.integration_id, soi.pos_menu_code
            """, nativeQuery = true)
    List<MenuSum> sumByPosMenuCode(@Param("storeId") Long storeId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 최근 영업일 순판매량을 메뉴와 실제 차감에 쓰는 주문 유형별로 묶는다. 메뉴 미연결 줄도 매장 비율에는 포함한다. */
    @Query(value = """
            SELECT soi.menu_id AS "menuId",
                   COALESCE(soi.order_type, so.order_type, 'UNKNOWN') AS "orderType",
                   SUM(soi.quantity - soi.canceled_quantity) AS "quantity"
            FROM sales_order_item soi
            JOIN sales_order so ON so.sales_order_id = soi.sales_order_id
            WHERE so.store_id = :storeId AND so.business_date BETWEEN :from AND :to
            GROUP BY soi.menu_id, COALESCE(soi.order_type, so.order_type, 'UNKNOWN')
            """, nativeQuery = true)
    List<MenuOrderTypeSum> sumByMenuAndOrderType(@Param("storeId") Long storeId, @Param("from") LocalDate from,
                                                @Param("to") LocalDate to);

    interface MenuOrderTypeSum {
        Long getMenuId();
        String getOrderType();
        Long getQuantity();
    }

    /**
     * (POS 연동, POS 메뉴 코드)별 첫 판매 영업일 'YYYY-MM-DD' (#311 메뉴 분석의 출시 직후 제외).
     * 모두 취소된 줄(quantity = canceled_quantity)은 판매로 보지 않는다. 판매가 있는 코드만 나온다
     */
    @Query(value = """
            SELECT so.integration_id AS "integrationId", soi.pos_menu_code AS "posMenuCode",
                   to_char(MIN(so.business_date), 'YYYY-MM-DD') AS "firstSoldDate"
            FROM sales_order so
            JOIN sales_order_item soi ON soi.sales_order_id = so.sales_order_id
            WHERE so.store_id = :storeId AND soi.quantity > soi.canceled_quantity
            GROUP BY so.integration_id, soi.pos_menu_code
            """, nativeQuery = true)
    List<MenuFirstSold> findFirstSoldByPosMenuCode(@Param("storeId") Long storeId);

    interface MenuFirstSold {
        Long getIntegrationId();
        String getPosMenuCode();
        String getFirstSoldDate();
    }

    interface MenuSum {
        Long getIntegrationId();
        String getPosMenuCode();
        String getPosName();
        Long getQuantity();
        BigDecimal getSalesAmount();
    }

    /** 묶음 하나의 합계 (반올림 전). bucket 은 'YYYY-MM-DD' 또는 시 'HH' */
    interface SalesSum {
        String getBucket();
        BigDecimal getSalesAmount();
        BigDecimal getGrossAmount();
        BigDecimal getDiscountAmount();
        Long getOrderCount();
    }
}
