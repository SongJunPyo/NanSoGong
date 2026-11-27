package com.nansogong;

import com.nansogong.dto.PosOrder;
import com.nansogong.dto.PosOrder.Line;
import com.nansogong.dto.PosOrder.Option;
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
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * POS 판매 저장 흐름 (SalesService.saveOrders): 실제 DB(Testcontainers)로 저장 · 중복 무시 · 메뉴 번호 채우기를 확인한다.
 * saveOrders 는 주문마다 따로 커밋하므로 @Transactional 을 붙이지 않고, 테스트마다 새 매장 · 연동을 만든다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesOrderFlowTest {

    @Autowired SalesService salesService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired SalesOrderRepository salesOrderRepository;
    @Autowired SalesOrderItemRepository salesOrderItemRepository;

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
        return new PosOrder(orderId, Instant.parse("2026-11-26T23:30:00Z"), null, status, new BigDecimal("10000"),
                null, null, null, Map.of("posOrderId", orderId), List.of(lines));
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
    void 처음부터_취소된_수량은_그대로_저장한다() {
        salesService.saveOrders(storeId, integrationId, List.of(order("O-4", SalesOrderStatus.CANCELED, americano(2, 2))));

        assertThat(itemsOf("O-4")).singleElement().satisfies(i -> {
            assertThat(i.getQuantity()).isEqualTo(2);
            assertThat(i.getCanceledQuantity()).isEqualTo(2);    // 차감 수량 = 2 − 2 = 0
        });
    }

    @Test
    void 한_주문이_실패해도_나머지_주문은_저장한다() {
        // 메뉴 이름이 100자를 넘으면 DB 에서 거부된다
        Line tooLong = new Line("M001", "가".repeat(101), 1, 0, new BigDecimal("4500"), BigDecimal.ZERO, List.of());

        SalesSaveResult result = salesService.saveOrders(storeId, integrationId, List.of(
                order("O-5", SalesOrderStatus.COMPLETED, americano(1, 0)),
                order("O-6", SalesOrderStatus.COMPLETED, tooLong),
                order("O-7", SalesOrderStatus.COMPLETED, americano(1, 0))));

        assertThat(result.saved()).isEqualTo(2);
        assertThat(result.failedOrderIds()).containsExactly("O-6");
        assertThat(salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, "O-6")).isEmpty();   // 주문 행도 함께 롤백
        assertThat(itemsOf("O-5")).hasSize(1);
        assertThat(itemsOf("O-7")).hasSize(1);
    }
}
