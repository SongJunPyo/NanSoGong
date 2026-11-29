package com.nansogong;

import com.nansogong.dto.PosOrder;
import com.nansogong.dto.PosOrder.Line;
import com.nansogong.dto.PosOrder.Option;
import com.nansogong.dto.SalesDeductTarget;
import com.nansogong.dto.SalesSaveResult;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrder;
import com.nansogong.model.SalesOrderItem;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.MenuService;
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * POS 판매 저장 흐름 (SalesService.saveOrders): 실제 DB(Testcontainers)로 저장 · 중복 무시 · 메뉴 번호 채우기를 확인한다.
 * saveOrders 는 주문마다 따로 커밋하므로 @Transactional 을 붙이지 않고, 테스트마다 새 매장 · 연동을 만든다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesOrderFlowTest {

    @Autowired SalesService salesService;
    @MockitoSpyBean MenuService menuService;   // 일시 오류 흉내용. 평소에는 실제 동작 그대로
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired SalesOrderRepository salesOrderRepository;
    @Autowired SalesOrderItemRepository salesOrderItemRepository;
    @Autowired PlatformTransactionManager transactionManager;

    private static final Option SHOT = new Option("O101", "샷 추가", 1, new BigDecimal("500"));
    private static final Option LESS_ICE = new Option("O900", "얼음 적게", 1, BigDecimal.ZERO);

    Long storeId;
    Long integrationId;
    Long americanoId;
    Long shotId;

    @BeforeEach
    void setUp() {
        Member member = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000"));
        Store store = storeRepository.save(Store.create(member.getId(), "%09d1".formatted(member.getId()), "테스트카페", "테스트", LocalDate.of(2026, 1, 1)));
        storeId = store.getId();
        integrationId = integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-" + UUID.randomUUID(), "test/ref")).getId();

        americanoId = menuRepository.save(Menu.create(storeId, "아메리카노", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, americanoId, "샷 추가", new BigDecimal("500"), MenuSource.POS)).getId();

        // M001 = 아메리카노, M001+O101 = 샷 추가, M001+O900 = 얼음 적게(제외). M999 는 연결 안 됨
        PosMenuMapping menuMap = PosMenuMapping.unmapped(storeId, integrationId, "M001", "", "아메리카노");
        menuMap.mapTo(americanoId);
        PosMenuMapping shotMap = PosMenuMapping.unmapped(storeId, integrationId, "M001", "O101", "샷 추가");
        shotMap.mapTo(shotId);
        PosMenuMapping lessIce = PosMenuMapping.unmapped(storeId, integrationId, "M001", "O900", "얼음 적게");
        lessIce.exclude();
        mappingRepository.saveAll(List.of(menuMap, shotMap, lessIce));
    }

    private Line americano(int qty, int canceled, Option... options) {
        return new Line("M001", "아메리카노", qty, canceled, new BigDecimal("4500"), BigDecimal.ZERO, List.of(options));
    }

    private PosOrder order(String orderId, SalesOrderStatus status, Line... lines) {
        return order(orderId, status, null, lines);
    }

    private PosOrder order(String orderId, SalesOrderStatus status, Instant sourceUpdatedAt, Line... lines) {
        Instant canceledAt = status == SalesOrderStatus.COMPLETED ? null : Instant.parse("2026-11-27T00:10:00Z");
        return new PosOrder(orderId, Instant.parse("2026-11-26T23:30:00Z"), null, status, new BigDecimal("10000"),
                null, canceledAt, sourceUpdatedAt, Map.of("posOrderId", orderId), List.of(lines));
    }

    private Line latte(int qty, int canceled) {
        return new Line("M002", "카페라떼", qty, canceled, new BigDecimal("5000"), BigDecimal.ZERO, List.of());
    }

    private SalesOrder orderOf(String orderId) {
        return salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, orderId).orElseThrow();
    }

    private List<SalesOrderItem> itemsOf(String orderId) {
        SalesOrder order = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, orderId).orElseThrow();
        return salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(order.getId());
    }

    @Test
    void 주문을_저장하면_줄을_합치고_메뉴_번호를_채워_차감_전으로_둔다() {
        Line unmapped = new Line("M999", "신메뉴", 1, 0, new BigDecimal("6000"), BigDecimal.ZERO, List.of());
        // 아메리카노+샷 1잔, 신메뉴 1잔, 아메리카노+샷 1잔, 아메리카노+얼음적게 1잔
        SalesSaveResult result = salesService.saveOrders(storeId, integrationId, List.of(order("O-1", SalesOrderStatus.COMPLETED,
                americano(1, 0, SHOT), unmapped, americano(1, 0, SHOT), americano(1, 0, LESS_ICE))));

        assertThat(result.saved()).isEqualTo(1);
        assertThat(result.failedOrderIds()).isEmpty();

        SalesOrder order = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, "O-1").orElseThrow();
        assertThat(order.getStoreId()).isEqualTo(storeId);
        assertThat(order.getBusinessDate()).isEqualTo(LocalDate.of(2026, 11, 27));   // UTC 11-26 23:30 = 한국 11-27 08:30
        assertThat(order.getOrderType()).isEqualTo(SalesOrderType.UNKNOWN);
        assertThat(order.getRawPayload()).containsEntry("posOrderId", "O-1");

        List<SalesOrderItem> items = itemsOf("O-1");
        assertThat(items).extracting(SalesOrderItem::getLineNo).containsExactly(1, 2, 3);
        assertThat(items).allSatisfy(i -> {
            assertThat(i.getStoreId()).isEqualTo(storeId);
            assertThat(i.getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);
        });

        SalesOrderItem withShot = items.get(0);      // 아메리카노+샷 두 줄이 한 줄로
        assertThat(withShot.getQuantity()).isEqualTo(2);
        assertThat(withShot.getMenuId()).isEqualTo(americanoId);
        assertThat(withShot.getOptions()).singleElement().satisfies(o -> assertThat(o.menuId()).isEqualTo(shotId));
        assertThat(withShot.getAmount()).isEqualByComparingTo("10000");   // (4500 + 500) × 2

        assertThat(items.get(1).getMenuId()).isNull();                   // 연결 안 된 메뉴
        assertThat(items.get(2).getMenuId()).isEqualTo(americanoId);
        assertThat(items.get(2).getOptions()).singleElement().satisfies(o -> assertThat(o.menuId()).isNull());   // 제외 옵션
    }

    @Test
    void 같은_주문을_다시_받으면_새로_저장하지_않는다() {
        PosOrder order = order("O-2", SalesOrderStatus.COMPLETED, americano(2, 0));

        SalesSaveResult first = salesService.saveOrders(storeId, integrationId, List.of(order));
        SalesSaveResult again = salesService.saveOrders(storeId, integrationId, List.of(order));
        SalesSaveResult sameBatch = salesService.saveOrders(storeId, integrationId,
                List.of(order("O-3", SalesOrderStatus.COMPLETED, americano(1, 0)), order("O-3", SalesOrderStatus.COMPLETED, americano(1, 0))));

        assertThat(first.saved()).isEqualTo(1);
        assertThat(again.saved()).isZero();
        assertThat(again.duplicated()).isEqualTo(1);
        assertThat(sameBatch.saved()).isEqualTo(1);
        assertThat(sameBatch.duplicated()).isEqualTo(1);
        assertThat(itemsOf("O-2")).singleElement().satisfies(i -> assertThat(i.getQuantity()).isEqualTo(2));
    }

    @Test
    void 취소가_다시_오면_늘어난_취소_수량만_반영한다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("C-1", SalesOrderStatus.COMPLETED, americano(3, 0))));

        // 1잔 부분 취소 → 같은 취소 한 번 더 → 남은 2잔 취소
        SalesSaveResult partial = salesService.saveOrders(storeId, integrationId,
                List.of(order("C-1", SalesOrderStatus.PARTIALLY_REFUNDED, americano(3, 1))));
        assertThat(partial.cancelUpdated()).isEqualTo(1);
        assertThat(itemsOf("C-1")).singleElement().satisfies(i -> assertThat(i.getCanceledQuantity()).isEqualTo(1));
        assertThat(orderOf("C-1").getStatus()).isEqualTo(SalesOrderStatus.PARTIALLY_REFUNDED);

        SalesSaveResult sameAgain = salesService.saveOrders(storeId, integrationId,
                List.of(order("C-1", SalesOrderStatus.PARTIALLY_REFUNDED, americano(3, 1))));
        assertThat(sameAgain.cancelUpdated()).isZero();
        assertThat(sameAgain.duplicated()).isEqualTo(1);

        salesService.saveOrders(storeId, integrationId, List.of(order("C-1", SalesOrderStatus.CANCELED, americano(3, 3))));
        assertThat(itemsOf("C-1")).singleElement().satisfies(i -> {
            assertThat(i.getQuantity()).isEqualTo(3);              // 판매 수량은 그대로
            assertThat(i.getCanceledQuantity()).isEqualTo(3);
            assertThat(i.getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);
        });
        SalesOrder canceled = orderOf("C-1");
        assertThat(canceled.getStatus()).isEqualTo(SalesOrderStatus.CANCELED);
        assertThat(canceled.getCanceledAt()).isNotNull();
        assertThat(salesOrderRepository.findAll()).filteredOn(o -> o.getExternalOrderId().equals("C-1")
                && o.getIntegrationId().equals(integrationId)).hasSize(1);     // 주문 행이 늘지 않음
    }

    @Test
    void 취소_수량이_줄어든_재수신은_무시한다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("C-2", SalesOrderStatus.CANCELED, americano(2, 2))));

        SalesSaveResult result = salesService.saveOrders(storeId, integrationId,
                List.of(order("C-2", SalesOrderStatus.COMPLETED, americano(2, 0))));

        assertThat(result.duplicated()).isEqualTo(1);
        assertThat(itemsOf("C-2")).singleElement().satisfies(i -> assertThat(i.getCanceledQuantity()).isEqualTo(2));
        assertThat(orderOf("C-2").getStatus()).isEqualTo(SalesOrderStatus.CANCELED);   // 상태도 되돌리지 않음
    }

    @Test
    void POS_수정_시각이_오래된_재수신은_무시한다() {
        Instant t1 = Instant.parse("2026-11-27T01:00:00Z");
        Instant t0 = t1.minusSeconds(60);
        Instant t2 = t1.plusSeconds(60);
        salesService.saveOrders(storeId, integrationId, List.of(order("C-3", SalesOrderStatus.COMPLETED, t1, americano(2, 0))));

        SalesSaveResult stale = salesService.saveOrders(storeId, integrationId,
                List.of(order("C-3", SalesOrderStatus.PARTIALLY_REFUNDED, t0, americano(2, 1))));
        assertThat(stale.duplicated()).isEqualTo(1);
        assertThat(itemsOf("C-3")).singleElement().satisfies(i -> assertThat(i.getCanceledQuantity()).isZero());

        SalesSaveResult newer = salesService.saveOrders(storeId, integrationId,
                List.of(order("C-3", SalesOrderStatus.PARTIALLY_REFUNDED, t2, americano(2, 1))));
        assertThat(newer.cancelUpdated()).isEqualTo(1);
        assertThat(itemsOf("C-3")).singleElement().satisfies(i -> assertThat(i.getCanceledQuantity()).isEqualTo(1));
        assertThat(orderOf("C-3").getSourceUpdatedAt()).isEqualTo(t2);
    }

    @Test
    void 줄_순서가_바뀌어_와도_같은_줄에_반영한다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("C-4", SalesOrderStatus.COMPLETED,
                americano(1, 0, SHOT), latte(2, 0))));

        salesService.saveOrders(storeId, integrationId, List.of(order("C-4", SalesOrderStatus.PARTIALLY_REFUNDED,
                latte(2, 1), americano(1, 0, SHOT))));

        List<SalesOrderItem> items = itemsOf("C-4");
        assertThat(items.get(0).getPosMenuCode()).isEqualTo("M001");
        assertThat(items.get(0).getCanceledQuantity()).isZero();
        assertThat(items.get(1).getPosMenuCode()).isEqualTo("M002");
        assertThat(items.get(1).getCanceledQuantity()).isEqualTo(1);
    }

    @Test
    void 저장된_항목과_맞지_않는_줄은_반영하지_않는다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("C-5", SalesOrderStatus.COMPLETED,
                americano(2, 0), latte(1, 0))));

        // 라떼 수량이 1 → 2 로 바뀌어 옴 (취소 1), 처음 보는 메뉴도 섞여 옴. 아메리카노 취소만 반영된다
        Line unknown = new Line("M777", "처음 보는 메뉴", 1, 1, new BigDecimal("3000"), BigDecimal.ZERO, List.of());
        SalesSaveResult result = salesService.saveOrders(storeId, integrationId, List.of(order("C-5",
                SalesOrderStatus.PARTIALLY_REFUNDED, americano(2, 1), latte(2, 1), unknown)));

        assertThat(result.cancelUpdated()).isEqualTo(1);
        List<SalesOrderItem> items = itemsOf("C-5");
        assertThat(items).hasSize(2);                                         // 새 줄을 만들지 않음
        assertThat(items.get(0).getCanceledQuantity()).isEqualTo(1);          // 아메리카노
        assertThat(items.get(1).getQuantity()).isEqualTo(1);                  // 라떼는 그대로
        assertThat(items.get(1).getCanceledQuantity()).isZero();
    }

    @Test
    void 같은_주문의_취소가_동시에_와도_큰_취소_수량이_남는다() throws Exception {
        salesService.saveOrders(storeId, integrationId, List.of(order("C-6", SalesOrderStatus.COMPLETED, americano(3, 0))));

        // 1잔 취소와 3잔 취소가 동시에 도착. 잠금이 없으면 늦게 끝난 1잔 취소가 3을 1로 덮어쓸 수 있다
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<SalesSaveResult> one = pool.submit(() -> {
                start.await();
                return salesService.saveOrders(storeId, integrationId,
                        List.of(order("C-6", SalesOrderStatus.PARTIALLY_REFUNDED, americano(3, 1))));
            });
            Future<SalesSaveResult> all = pool.submit(() -> {
                start.await();
                return salesService.saveOrders(storeId, integrationId,
                        List.of(order("C-6", SalesOrderStatus.CANCELED, americano(3, 3))));
            });
            start.countDown();
            assertThat(one.get().failedOrderIds()).isEmpty();
            assertThat(all.get().failedOrderIds()).isEmpty();
        } finally {
            pool.shutdown();
        }

        assertThat(itemsOf("C-6")).singleElement().satisfies(i -> assertThat(i.getCanceledQuantity()).isEqualTo(3));
    }

    @Test
    void 처음_보는_주문의_판매와_취소가_동시에_와도_취소가_남는다() throws Exception {
        // 어느 쪽이 먼저 저장되든: 취소가 먼저면 판매(취소 0)는 변화 없음, 판매가 먼저면 취소가 재수신으로 반영된다
        for (int round = 0; round < 5; round++) {
            String orderId = "C-7-" + round;
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<SalesSaveResult> sale = pool.submit(() -> {
                    start.await();
                    return salesService.saveOrders(storeId, integrationId,
                            List.of(order(orderId, SalesOrderStatus.COMPLETED, americano(2, 0))));
                });
                Future<SalesSaveResult> cancel = pool.submit(() -> {
                    start.await();
                    return salesService.saveOrders(storeId, integrationId,
                            List.of(order(orderId, SalesOrderStatus.CANCELED, americano(2, 2))));
                });
                start.countDown();
                assertThat(sale.get().failedOrderIds()).isEmpty();
                assertThat(cancel.get().failedOrderIds()).isEmpty();
            } finally {
                pool.shutdown();
            }
            assertThat(itemsOf(orderId)).singleElement().satisfies(i -> assertThat(i.getCanceledQuantity()).isEqualTo(2));
        }
    }

    @Test
    void 처음부터_취소된_수량은_그대로_저장한다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("O-4", SalesOrderStatus.CANCELED, americano(2, 2))));

        assertThat(itemsOf("O-4")).singleElement().satisfies(i -> {
            assertThat(i.getQuantity()).isEqualTo(2);
            assertThat(i.getCanceledQuantity()).isEqualTo(2);    // 차감 수량 = 2 − 2 = 0
        });
    }

    @Test
    void 한_주문이_일시적으로_실패해도_나머지는_저장하고_다시_보내면_저장된다() {
        // 메뉴 조회 중 일시 오류(DB 연결 끊김 등)를 흉내 낸다. 값이 틀린 주문은 PosOrder 에서 먼저 걸러져 여기까지 오지 않는다
        Line flaky = new Line("M500", "일시 오류 메뉴", 1, 0, new BigDecimal("4500"), BigDecimal.ZERO, List.of());
        doThrow(new TransientDataAccessResourceException("일시 오류"))
                .when(menuService).resolve(eq(storeId), eq(integrationId), eq("M500"), anyList());

        SalesSaveResult result = salesService.saveOrders(storeId, integrationId, List.of(
                order("O-5", SalesOrderStatus.COMPLETED, americano(1, 0)),
                order("O-6", SalesOrderStatus.COMPLETED, flaky),
                order("O-7", SalesOrderStatus.COMPLETED, americano(1, 0))));

        assertThat(result.saved()).isEqualTo(2);
        assertThat(result.failedOrderIds()).containsExactly("O-6");
        assertThat(salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, "O-6")).isEmpty();   // 주문 행도 함께 롤백
        assertThat(itemsOf("O-5")).hasSize(1);
        assertThat(itemsOf("O-7")).hasSize(1);

        // 오류가 풀린 뒤 같은 묶음을 그대로 다시 보내면 실패했던 주문만 새로 저장된다
        reset(menuService);
        SalesSaveResult retry = salesService.saveOrders(storeId, integrationId, List.of(
                order("O-5", SalesOrderStatus.COMPLETED, americano(1, 0)),
                order("O-6", SalesOrderStatus.COMPLETED, flaky),
                order("O-7", SalesOrderStatus.COMPLETED, americano(1, 0))));
        assertThat(retry.saved()).isEqualTo(1);
        assertThat(retry.duplicated()).isEqualTo(2);
        assertThat(itemsOf("O-6")).hasSize(1);
    }

    // ---- 재고 차감용 메서드 (getItemForDeduct · markDeductStatus) ----

    @Test
    void 차감할_판매_항목을_재고용_모양으로_돌려준다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("D-1", SalesOrderStatus.COMPLETED, americano(3, 1, SHOT))));
        SalesOrderItem saved = itemsOf("D-1").getFirst();

        SalesDeductTarget target = deductTarget(saved.getId());

        assertThat(target.salesOrderItemId()).isEqualTo(saved.getId());
        assertThat(target.storeId()).isEqualTo(storeId);
        assertThat(target.integrationId()).isEqualTo(integrationId);
        assertThat(target.posMenuCode()).isEqualTo("M001");
        assertThat(target.menuId()).isEqualTo(americanoId);
        assertThat(target.options()).singleElement().satisfies(o -> {
            assertThat(o.code()).isEqualTo("O101");
            assertThat(o.qty()).isEqualTo(1);
            assertThat(o.menuId()).isEqualTo(shotId);
        });
        assertThat(target.orderedAt()).isEqualTo(Instant.parse("2026-11-26T23:30:00Z"));
        assertThat(target.orderType()).isEqualTo(SalesOrderType.UNKNOWN);
        assertThat(target.deductStatus()).isEqualTo(SalesDeductStatus.PENDING);
        assertThat(target.deductQuantity()).isEqualTo(2);    // 3잔 − 취소 1잔
    }

    @Test
    void 차감_결과를_저장한다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("D-2", SalesOrderStatus.COMPLETED, americano(1, 0), latte(1, 0))));
        List<SalesOrderItem> items = itemsOf("D-2");

        markInTx(items.get(0).getId(), SalesDeductStatus.DONE, null);
        markInTx(items.get(1).getId(), SalesDeductStatus.NEEDS_FIX, "메뉴 미연결: M002");

        List<SalesOrderItem> after = itemsOf("D-2");
        assertThat(after.get(0).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(after.get(1).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(after.get(1).getProcessingError()).isEqualTo("메뉴 미연결: M002");

        // 매핑을 보완하고 다시 처리 → DONE, 사유는 지워진다. 이미 DONE 인 항목은 다른 상태로 못 바꾼다
        markInTx(items.get(1).getId(), SalesDeductStatus.DONE, null);
        assertThat(itemsOf("D-2").get(1).getProcessingError()).isNull();
        assertThatThrownBy(() -> markInTx(items.get(0).getId(), SalesDeductStatus.SKIPPED, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 없는_판매_항목이면_404() {
        assertThatThrownBy(() -> deductTarget(Long.MAX_VALUE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> markInTx(Long.MAX_VALUE, SalesDeductStatus.DONE, null))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void 차감하는_동안에는_같은_주문의_취소_재수신이_기다린다() throws Exception {
        salesService.saveOrders(storeId, integrationId, List.of(order("D-3", SalesOrderStatus.COMPLETED, americano(3, 0))));
        Long itemId = itemsOf("D-3").getFirst().getId();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // deductForSale 흉내: 트랜잭션 안에서 항목을 읽고(주문 행 잠금) 잠시 붙잡고 있는다
            Future<Integer> deduct = pool.submit(() -> tx.execute(status -> {
                SalesDeductTarget target = salesService.getItemForDeduct(itemId);
                locked.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return target.deductQuantity();
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            Future<SalesSaveResult> cancel = pool.submit(() -> salesService.saveOrders(storeId, integrationId,
                    List.of(order("D-3", SalesOrderStatus.PARTIALLY_REFUNDED, americano(3, 1)))));
            assertThatThrownBy(() -> cancel.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);   // 잠금 때문에 대기

            release.countDown();
            assertThat(deduct.get(10, TimeUnit.SECONDS)).isEqualTo(3);                  // 차감은 취소 전 수량으로
            assertThat(cancel.get(10, TimeUnit.SECONDS).cancelUpdated()).isEqualTo(1);  // 그다음 취소가 반영된다
        } finally {
            release.countDown();
            pool.shutdown();
        }
        assertThat(itemsOf("D-3").getFirst().getCanceledQuantity()).isEqualTo(1);
    }

    @Test
    void 이_매장의_POS_연동이_아니면_400이고_아무것도_저장하지_않는다() {
        Member other = memberRepository.save(
                Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "다른", "010-1111-1111"));
        Long otherStoreId = storeRepository.save(
                Store.create(other.getId(), "%09d1".formatted(other.getId()), "다른카페", "다른", LocalDate.of(2026, 1, 1))).getId();
        Long otherStorePosId = integrationRepository.save(
                Integration.connect(otherStoreId, IntegrationProvider.TOSS_PLACE, "TP-" + UUID.randomUUID(), "test/ref")).getId();
        Long supplierId = integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.SUPPLIER, "SP-" + UUID.randomUUID(), "test/ref")).getId();

        for (Long wrongId : List.of(otherStorePosId, supplierId, Long.MAX_VALUE)) {
            assertThatThrownBy(() -> salesService.saveOrders(storeId, wrongId,
                    List.of(order("W-1", SalesOrderStatus.COMPLETED, americano(1, 0)))))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
            assertThat(salesOrderRepository.findByIntegrationIdAndExternalOrderId(wrongId, "W-1")).isEmpty();
        }
    }

    @Test
    void 한_매장에_POS가_둘이고_코드가_같으면_판매를_받은_POS의_메뉴로_저장한다() {
        // POS A(setUp)의 M001 = 아메리카노(+ O101 샷). POS B 의 M001 = 크로플, O101 은 연결 안 됨
        Long posB = integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-" + UUID.randomUUID(), "test/ref")).getId();
        Long croffleId = menuRepository.save(Menu.create(storeId, "크로플", "디저트", new BigDecimal("4800"), MenuSource.POS)).getId();
        PosMenuMapping croffleMap = PosMenuMapping.unmapped(storeId, posB, "M001", "", "크로플");
        croffleMap.mapTo(croffleId);
        mappingRepository.save(croffleMap);

        salesService.saveOrders(storeId, integrationId, List.of(order("P-1", SalesOrderStatus.COMPLETED, americano(1, 0, SHOT))));
        salesService.saveOrders(storeId, posB, List.of(order("P-1", SalesOrderStatus.COMPLETED, americano(1, 0, SHOT))));

        SalesOrderItem fromA = itemsOf("P-1").getFirst();
        assertThat(fromA.getMenuId()).isEqualTo(americanoId);
        assertThat(fromA.getOptions()).singleElement().satisfies(o -> assertThat(o.menuId()).isEqualTo(shotId));

        // 같은 주문번호라도 연동이 다르면 다른 주문이다 (UNIQUE (integration_id, external_order_id))
        SalesOrder orderB = salesOrderRepository.findByIntegrationIdAndExternalOrderId(posB, "P-1").orElseThrow();
        SalesOrderItem fromB = salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(orderB.getId()).getFirst();
        assertThat(fromB.getMenuId()).isEqualTo(croffleId);
        assertThat(fromB.getOptions()).singleElement().satisfies(o -> assertThat(o.menuId()).isNull());   // B 에는 샷 연결이 없음

        // 재고 차감도 판매를 받은 연동으로 resolve 를 다시 부를 수 있게 돌려준다
        assertThat(deductTarget(fromB.getId()).integrationId()).isEqualTo(posB);
    }

    @Test
    void 취소_반영이_먼저_잠근_뒤_차감이_들어와도_취소_후_수량으로_차감하고_취소_수량을_지킨다() throws Exception {
        salesService.saveOrders(storeId, integrationId, List.of(order("D-4", SalesOrderStatus.COMPLETED, americano(3, 0))));
        Long itemId = itemsOf("D-4").getFirst().getId();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        CountDownLatch cancelLocked = new CountDownLatch(1);
        CountDownLatch releaseCancel = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 취소 재수신 흉내: 주문 행을 잠그고 1잔 취소를 반영한 채 커밋을 잠시 미룬다 (saveOrders 의 applyReceivedAgain 과 같은 순서)
            Future<?> cancel = pool.submit(() -> tx.executeWithoutResult(status -> {
                SalesOrder order = salesOrderRepository.findForUpdate(integrationId, "D-4").orElseThrow();
                salesOrderItemRepository.findById(itemId).orElseThrow().increaseCanceledQuantity(1);
                order.applyCancel(SalesOrderStatus.PARTIALLY_REFUNDED, Instant.parse("2026-11-27T00:10:00Z"), null);
                cancelLocked.countDown();
                try {
                    releaseCancel.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(cancelLocked.await(10, TimeUnit.SECONDS)).isTrue();

            // deductForSale 흉내: 같은 트랜잭션에서 항목을 읽고 결과를 기록한다
            Future<Integer> deduct = pool.submit(() -> tx.execute(status -> {
                SalesDeductTarget target = salesService.getItemForDeduct(itemId);
                salesService.markDeductStatus(itemId, SalesDeductStatus.DONE, null);
                return target.deductQuantity();
            }));
            Thread.sleep(500);              // 차감 쪽이 주문 행 잠금을 기다리는 상태가 되도록
            releaseCancel.countDown();      // 취소 커밋 → 차감 진행

            cancel.get(10, TimeUnit.SECONDS);
            assertThat(deduct.get(10, TimeUnit.SECONDS)).isEqualTo(2);          // 3잔 − 취소 1잔
        } finally {
            releaseCancel.countDown();
            pool.shutdown();
        }
        assertThat(itemsOf("D-4")).singleElement().satisfies(i -> {
            assertThat(i.getCanceledQuantity()).isEqualTo(1);                    // 상태 저장이 취소 수량을 덮어쓰지 않는다
            assertThat(i.getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        });
    }

    /** 재고 차감처럼 트랜잭션 안에서 판매 항목을 읽는다 (getItemForDeduct 는 MANDATORY) */
    private SalesDeductTarget deductTarget(Long itemId) {
        return new TransactionTemplate(transactionManager).execute(status -> salesService.getItemForDeduct(itemId));
    }

    /** 재고 차감처럼 트랜잭션 안에서 차감 상태를 저장한다 (markDeductStatus 는 MANDATORY) */
    private void markInTx(Long itemId, SalesDeductStatus status, String error) {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> salesService.markDeductStatus(itemId, status, error));
    }

    @Test
    void 차감용_메서드는_트랜잭션_밖에서_부르면_막는다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("D-5", SalesOrderStatus.COMPLETED, americano(1, 0))));
        Long itemId = itemsOf("D-5").getFirst().getId();

        assertThatThrownBy(() -> salesService.getItemForDeduct(itemId)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> salesService.markDeductStatus(itemId, SalesDeductStatus.DONE, null))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(itemsOf("D-5").getFirst().getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);
    }

    @Test
    void 옛_값을_가진_항목으로_차감_상태를_저장해도_다른_트랜잭션이_늘린_취소_수량을_덮어쓰지_않는다() throws Exception {
        salesService.saveOrders(storeId, integrationId, List.of(order("D-6", SalesOrderStatus.COMPLETED, americano(3, 0))));
        Long itemId = itemsOf("D-6").getFirst().getId();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        // 잠금 없이 Repository 로 바로: 상태 저장이 바뀐 칸만 UPDATE 하는지(@DynamicUpdate)만 본다
        CountDownLatch loaded = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> mark = pool.submit(() -> tx.executeWithoutResult(status -> {
                SalesOrderItem stale = salesOrderItemRepository.findById(itemId).orElseThrow();   // 취소 0 인 채로 읽음
                loaded.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                stale.markDeductStatus(SalesDeductStatus.DONE, null);
            }));
            assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
            tx.executeWithoutResult(status -> salesOrderItemRepository.findById(itemId).orElseThrow().increaseCanceledQuantity(1));
            release.countDown();
            mark.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdown();
        }

        assertThat(itemsOf("D-6")).singleElement().satisfies(i -> {
            assertThat(i.getCanceledQuantity()).isEqualTo(1);
            assertThat(i.getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        });
    }

    @Test
    void 단가의_끝자리_0_표기가_달라도_취소_재수신이_같은_줄에_반영된다() {
        // 저장은 4500.000 으로, 취소는 4500 으로 온다. DB 에는 4500.00 으로 저장되고 셋 다 같은 줄이다
        Line first = new Line("M001", "아메리카노", 2, 0, new BigDecimal("4500.000"), BigDecimal.ZERO,
                List.of(new Option("O101", "샷 추가", 1, new BigDecimal("500.0"))));
        Line cancel = new Line("M001", "아메리카노", 2, 1, new BigDecimal("4500"), BigDecimal.ZERO,
                List.of(new Option("O101", "샷 추가", 1, new BigDecimal("500"))));
        salesService.saveOrders(storeId, integrationId, List.of(order("S-1", SalesOrderStatus.COMPLETED, first)));

        SalesSaveResult result = salesService.saveOrders(storeId, integrationId,
                List.of(order("S-1", SalesOrderStatus.PARTIALLY_REFUNDED, cancel)));

        assertThat(result.cancelUpdated()).isEqualTo(1);
        assertThat(itemsOf("S-1")).singleElement().satisfies(i -> assertThat(i.getCanceledQuantity()).isEqualTo(1));
    }

    @Test
    void 차감_상태_저장이_동시에_와도_먼저_저장한_DONE_을_뒤늦은_호출이_덮지_못한다() throws Exception {
        salesService.saveOrders(storeId, integrationId, List.of(order("M-1", SalesOrderStatus.COMPLETED, americano(1, 0))));
        Long itemId = itemsOf("M-1").getFirst().getId();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        CountDownLatch doneMarked = new CountDownLatch(1);
        CountDownLatch releaseDone = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // ① DONE 저장 트랜잭션이 아직 커밋 전
            Future<?> done = pool.submit(() -> tx.executeWithoutResult(status -> {
                salesService.markDeductStatus(itemId, SalesDeductStatus.DONE, null);
                doneMarked.countDown();
                try {
                    releaseDone.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(doneMarked.await(10, TimeUnit.SECONDS)).isTrue();

            // ② 그사이 단독으로 들어온 NEEDS_FIX 저장. 잠금이 없으면 커밋 전 값(PENDING)을 읽고 그대로 저장해 버린다
            Future<?> needsFix = pool.submit(() -> tx.executeWithoutResult(status ->
                    salesService.markDeductStatus(itemId, SalesDeductStatus.NEEDS_FIX, "레시피 없음")));
            assertThatThrownBy(() -> needsFix.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);   // ①을 기다린다

            releaseDone.countDown();
            done.get(10, TimeUnit.SECONDS);
            // ① 커밋 뒤 ②는 DONE 을 읽고 거부된다
            assertThatThrownBy(() -> needsFix.get(10, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(IllegalStateException.class);
        } finally {
            releaseDone.countDown();
            pool.shutdown();
        }

        assertThat(itemsOf("M-1")).singleElement().satisfies(i -> {
            assertThat(i.getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
            assertThat(i.getProcessingError()).isNull();
        });
    }
}
