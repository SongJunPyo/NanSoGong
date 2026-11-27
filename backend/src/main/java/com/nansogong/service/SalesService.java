package com.nansogong.service;

import com.nansogong.dto.PosOrder;
import com.nansogong.dto.ResolvedMenu;
import com.nansogong.dto.SalesSaveResult;
import com.nansogong.model.SalesOrder;
import com.nansogong.model.SalesOrderItem;
import com.nansogong.model.SalesOrderItemOption;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 판매 · 매출. 지금은 재고 차감에 필요한 POS 판매 저장만 있다 (매출 조회 · 결제 · 비용은 범위 밖).
 * 규칙: docs/rules/domain.md 판매 → 재고 차감, 표 칸 주석 (sales_order · sales_order_item).
 */
@Slf4j
@Service
public class SalesService {

    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderItemRepository salesOrderItemRepository;
    private final MenuService menuService;
    /** 주문 1건마다 따로 커밋한다: 한 주문이 실패해도 앞뒤 주문 저장은 남는다 */
    private final TransactionTemplate perOrderTx;

    public SalesService(SalesOrderRepository salesOrderRepository, SalesOrderItemRepository salesOrderItemRepository,
                        MenuService menuService, PlatformTransactionManager transactionManager) {
        this.salesOrderRepository = salesOrderRepository;
        this.salesOrderItemRepository = salesOrderItemRepository;
        this.menuService = menuService;
        this.perOrderTx = new TransactionTemplate(transactionManager);
        this.perOrderTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * POS 주문 저장 (domain.md 도메인 사이 메서드 계약). 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다.
     * storeId · integrationId 는 부르는 쪽(수집 작업)이 연동 정보로 정한 값이다. 요청 본문 값을 그대로 넘기지 않는다.
     *
     * - 같은 (integrationId, 주문번호)가 이미 있으면 새로 저장하지 않는다 (취소 재수신 반영은 다음 단계에서 추가)
     * - 주문마다 따로 커밋한다. 실패한 주문은 failedOrderIds 로 돌려주고 나머지는 계속 저장한다
     *
     * TODO(예원 합의 3): 연동 쪽 확인 메서드가 생기면 맨 앞에서 integrationId 가 이 매장의 POS 연동인지 확인한다.
     *      그 전까지는 이 메서드를 화면 · 외부 요청 경로에 연결하지 않는다.
     */
    public SalesSaveResult saveOrders(Long storeId, Long integrationId, List<PosOrder> orders) {
        int saved = 0;
        int duplicated = 0;
        List<String> failed = new ArrayList<>();
        for (PosOrder order : orders) {
            try {
                Boolean isNew = perOrderTx.execute(status -> saveOne(storeId, integrationId, order));
                if (Boolean.TRUE.equals(isNew)) {
                    saved++;
                } else {
                    duplicated++;
                }
            } catch (DataIntegrityViolationException e) {
                // 같은 주문을 동시에 저장하면 한쪽은 UNIQUE 에 걸린다. 이미 저장됐으면 중복으로 본다
                if (salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, order.externalOrderId()).isPresent()) {
                    duplicated++;
                } else {
                    log.warn("판매 저장 실패: storeId={}, integrationId={}, externalOrderId={}",
                            storeId, integrationId, order.externalOrderId(), e);
                    failed.add(order.externalOrderId());
                }
            } catch (RuntimeException e) {
                log.warn("판매 저장 실패: storeId={}, integrationId={}, externalOrderId={}",
                        storeId, integrationId, order.externalOrderId(), e);
                failed.add(order.externalOrderId());
            }
        }
        log.info("판매 저장: storeId={}, integrationId={}, 새로 저장 {}, 중복 {}, 실패 {}",
                storeId, integrationId, saved, duplicated, failed.size());
        return new SalesSaveResult(saved, duplicated, failed);
    }

    /** 주문 1건 저장. 새로 저장했으면 true, 이미 있으면 false */
    private boolean saveOne(Long storeId, Long integrationId, PosOrder order) {
        if (salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, order.externalOrderId()).isPresent()) {
            return false;
        }
        SalesOrder saved = salesOrderRepository.save(SalesOrder.receive(storeId, integrationId, order.externalOrderId(),
                order.orderedAt(), order.orderType(), order.totalAmount(), order.discountAmount(), order.status(),
                order.canceledAt(), order.sourceUpdatedAt(), order.rawPayload()));

        List<PosOrder.Line> lines = order.mergedItems();
        List<SalesOrderItem> items = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            items.add(toItem(storeId, saved.getId(), i + 1, lines.get(i)));
        }
        salesOrderItemRepository.saveAll(items);
        return true;
    }

    /**
     * 합친 줄 → 판매 항목. resolve 로 메뉴 · 옵션의 앱 메뉴 번호를 채운다 (MAPPED 일 때만, 나머지는 null).
     * 차감 여부(EXCLUDED → SKIPPED, UNMAPPED → NEEDS_FIX)는 재고 쪽이 resolve 를 다시 불러 판단한다.
     * TODO(예원 합의 2): resolve 에 integrationId 가 추가되면 그대로 넘긴다.
     */
    private SalesOrderItem toItem(Long storeId, Long salesOrderId, int lineNo, PosOrder.Line line) {
        List<String> optionCodes = line.options().stream().map(PosOrder.Option::code).toList();
        ResolvedMenu resolved = menuService.resolve(storeId, line.posMenuCode(), optionCodes);
        Map<String, Long> optionMenuIds = resolved.options().stream()
                .filter(o -> o.menuId() != null)
                .collect(Collectors.toMap(ResolvedMenu.ResolvedOption::posOptionCode,
                        ResolvedMenu.ResolvedOption::menuId, (a, b) -> a));

        List<SalesOrderItemOption> options = line.options().stream()
                .map(o -> new SalesOrderItemOption(o.code(), o.name(), o.qty(), o.price(), optionMenuIds.get(o.code())))
                .toList();
        return SalesOrderItem.create(storeId, salesOrderId, lineNo, line.posMenuCode(), resolved.menuId(),
                line.menuName(), line.quantity(), line.canceledQuantity(), line.unitPrice(), line.discountAmount(), options);
    }
}
