package com.nansogong.service;

import com.nansogong.dto.PosOrder;
import com.nansogong.dto.PosPayment;
import com.nansogong.dto.ResolvedMenu;
import com.nansogong.dto.SalesCanceledItem;
import com.nansogong.dto.SalesDeductTarget;
import com.nansogong.dto.SalesSaveResult;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrder;
import com.nansogong.model.SalesOrderItem;
import com.nansogong.model.SalesOrderItemOption;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.SalesPaymentRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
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
    private final SalesPaymentRepository salesPaymentRepository;
    private final MenuService menuService;
    private final IntegrationService integrationService;
    private final PosMenuMappingService posMenuMappingService;   // 연결 행이 없는 POS 코드를 미연결로 추가 (연동 쪽 계약)
    /** 주문 1건마다 따로 커밋한다: 한 주문이 실패해도 앞뒤 주문 저장은 남는다 */
    private final TransactionTemplate perOrderTx;

    public SalesService(SalesOrderRepository salesOrderRepository, SalesOrderItemRepository salesOrderItemRepository,
                        SalesPaymentRepository salesPaymentRepository,
                        MenuService menuService, IntegrationService integrationService,
                        PosMenuMappingService posMenuMappingService, PlatformTransactionManager transactionManager) {
        this.salesOrderRepository = salesOrderRepository;
        this.salesOrderItemRepository = salesOrderItemRepository;
        this.salesPaymentRepository = salesPaymentRepository;
        this.menuService = menuService;
        this.integrationService = integrationService;
        this.posMenuMappingService = posMenuMappingService;
        this.perOrderTx = new TransactionTemplate(transactionManager);
        this.perOrderTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 이 연동이 받은 주문 중 결제 기록을 다시 확인할 주문 ID. 연동 서비스의 내부 수집용이다. */
    @Transactional(readOnly = true)
    public List<String> ordersNeedingPayments(Long integrationId, List<String> externalOrderIds) {
        return salesPaymentRepository.ordersNeedingPayments(integrationId, externalOrderIds);
    }

    /** 저장된 주문에만 결제 기록을 반영한다. 결제 웹훅이 주문보다 먼저 오면 건너뛴다. */
    public void savePayment(Long integrationId, PosPayment payment) {
        salesPaymentRepository.findOrder(integrationId, payment.externalOrderId())
                .ifPresent(order -> salesPaymentRepository.upsert(order, payment));
    }

    /**
     * POS 주문 저장 (domain.md 도메인 사이 메서드 계약). 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다.
     * storeId · integrationId 는 부르는 쪽(수집 작업)이 연동 정보로 정한 값이다. 요청 본문 값을 그대로 넘기지 않는다.
     *
     * - 같은 (integrationId, 주문번호)가 이미 있으면 새로 저장하지 않는다. 취소 수량이 늘어난 줄만 반영한다 (applyReceivedAgain)
     * - 주문마다 따로 커밋한다. 실패한 주문은 failedOrderIds 로 돌려주고 나머지는 계속 저장한다
     *
     * @throws ResponseStatusException 400: integrationId 가 이 매장의 POS 연동이 아닐 때 (IntegrationService.checkPosIntegration).
     *         맨 앞에서 한 번만 확인하고, 실패하면 주문을 하나도 저장하지 않는다 (판매 줄마다 다시 확인하지 않는다)
     */
    public SalesSaveResult saveOrders(Long storeId, Long integrationId, List<PosOrder> orders) {
        integrationService.checkPosIntegration(storeId, integrationId);
        int saved = 0;
        int cancelUpdated = 0;
        int duplicated = 0;
        List<String> failed = new ArrayList<>();
        for (PosOrder order : orders) {
            try {
                Outcome outcome;
                try {
                    outcome = perOrderTx.execute(status -> saveOne(storeId, integrationId, order));
                } catch (DataIntegrityViolationException e) {
                    // 처음 보는 주문을 동시에 저장하면 한쪽은 UNIQUE 에 걸린다. 다른 쪽이 먼저 저장했으면
                    // 한 번 더 처리해서 재수신으로 반영한다 (같이 온 취소 수량이 빠지지 않게). 아니면 진짜 실패
                    if (salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, order.externalOrderId()).isEmpty()) {
                        throw e;
                    }
                    outcome = perOrderTx.execute(status -> saveOne(storeId, integrationId, order));
                }
                switch (outcome) {
                    case SAVED -> saved++;
                    case CANCEL_UPDATED -> cancelUpdated++;
                    case null, default -> duplicated++;
                }
            } catch (RuntimeException e) {
                log.warn("판매 저장 실패: storeId={}, integrationId={}, externalOrderId={}",
                        storeId, integrationId, order.externalOrderId(), e);
                failed.add(order.externalOrderId());
            }
        }
        log.info("판매 저장: storeId={}, integrationId={}, 새로 저장 {}, 취소 반영 {}, 변화 없음 {}, 실패 {}",
                storeId, integrationId, saved, cancelUpdated, duplicated, failed.size());
        return new SalesSaveResult(saved, cancelUpdated, duplicated, failed);
    }

    // ---- 재고 차감(InventoryDeductService.deductForSale)이 부르는 메서드. 재고 쪽은 판매 Repository 를 직접 쓰지 않는다 ----

    /**
     * 차감할 판매 항목 1줄. 없으면 404. 부르는 쪽 트랜잭션 안에서만 부를 수 있다 (없으면 IllegalTransactionStateException). 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다 (결과의 storeId 를 쓴다).
     * deductForSale 의 트랜잭션 안에서 부르면 주문 행을 그 트랜잭션이 끝날 때까지 잠근다:
     * 그동안 같은 주문의 취소 재수신은 기다리므로, 읽은 취소 수량으로 차감 · 환원을 계산해도 어긋나지 않는다.
     *
     * 순서가 중요하다: 주문 행을 먼저 잠근 뒤에 항목을 읽는다. 항목을 먼저 읽으면, 취소 재수신이 잠금을 쥐고 있는 동안
     * 커밋 전(옛) 취소 수량을 읽은 채로 잠금을 기다렸다가 그 옛 값으로 차감하게 된다 (#79 리뷰 1).
     * 그래서 잠그기 전에는 항목 엔티티를 불러오지 않고 주문 번호만 조회한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)   // 트랜잭션 밖에서 부르면 잠금이 바로 풀려서 의미가 없다 → 막는다
    public SalesDeductTarget getItemForDeduct(Long salesOrderItemId) {
        SalesOrder order = lockOrderOf(salesOrderItemId);
        SalesOrderItem item = findItem(salesOrderItemId);   // 잠금을 잡은 뒤라 커밋된 최신 값
        if (SalesOrderItem.DEMO_SALES_ONLY.equals(item.getProcessingError())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "매출 시연 전용 자료는 재고에 반영하지 않습니다");
        }
        return SalesDeductTarget.of(item, order);
    }

    /**
     * 차감 결과 반영: DONE · NEEDS_FIX(사유 필수) · SKIPPED. 부르는 쪽 트랜잭션에 함께 묶인다 (장부 기록과 같이 커밋).
     * 상태 규칙은 SalesOrderItem.markDeductStatus (DONE 이후로는 바꿀 수 없음, PENDING 으로 되돌릴 수 없음).
     * 주문 행을 잠근 뒤 상태를 읽으므로, 동시에 두 번 불려도 DONE 이후 전환은 거부된다 (IllegalStateException).
     */
    @Transactional(propagation = Propagation.MANDATORY)   // 장부 기록과 같은 트랜잭션에서만 (따로 커밋되지 않게)
    public void markDeductStatus(Long salesOrderItemId, SalesDeductStatus status, String processingError) {
        // getItemForDeduct 없이 단독으로 불려도 주문 행을 먼저 잠근다 (같은 트랜잭션에서 이미 잠갔으면 그대로 통과).
        // 잠그지 않으면 두 호출이 모두 PENDING 을 읽고, 먼저 저장한 DONE 을 뒤늦은 NEEDS_FIX 가 덮을 수 있다 (#79 리뷰).
        // 잠근 뒤에 읽으므로 앞 호출이 커밋한 DONE 을 보고 SalesOrderItem.markDeductStatus 가 거부한다.
        lockOrderOf(salesOrderItemId);
        findItem(salesOrderItemId).markDeductStatus(status, processingError);
    }

    /**
     * 판매 항목이 속한 주문 행을 잠근다. 항목 엔티티는 불러오지 않고 주문 번호만 조회한 뒤 잠근다:
     * 잠그기 전에 항목을 불러오면 다른 트랜잭션이 커밋하기 전 값이 남는다. 없으면 404.
     */
    private SalesOrder lockOrderOf(Long salesOrderItemId) {
        Long salesOrderId = salesOrderItemRepository.findSalesOrderIdById(salesOrderItemId)
                .orElseThrow(() -> itemNotFound(salesOrderItemId));
        return salesOrderRepository.findByIdForUpdate(salesOrderId).orElseThrow();
    }

    /**
     * 차감 상태가 status 인 판매 항목 번호 (재고 차감 작업이 모아서 처리한다). 잠그지 않는다: 처리할 때 getItemForDeduct 가 잠근다.
     * 번호가 afterId 보다 큰 것을 번호 순으로 limit 개. 다음 페이지는 마지막 번호를 afterId 로 넘겨 받는다 (처음은 0).
     * 앞쪽 항목이 계속 실패하거나 고쳐지지 않아도 뒤의 항목까지 넘겨 볼 수 있게 한다.
     */
    @Transactional(readOnly = true)
    public List<Long> findItemIdsByDeductStatus(SalesDeductStatus status, long afterId, int limit) {
        return salesOrderItemRepository.findIdsByDeductStatus(status, afterId, PageRequest.of(0, limit, Sort.by("id")));
    }

    /**
     * 차감이 끝났고(DONE) 취소가 있으며 updatedSince 이후에 바뀐 판매 항목과 누적 취소 수량. 번호가 afterId 보다 큰 것을 번호 순으로 limit 개.
     * 다음 페이지는 마지막 번호를 afterId 로 넘겨 받는다 (처음은 0). 후보를 끝까지 넘겨 봐야 오래된 후보가 뒤로 밀려 빠지지 않는다.
     * 재고 쪽이 취소 환원을 반영했는지는 장부(재고 도메인)에만 있으므로, 여기서는 후보만 돌려준다.
     */
    @Transactional(readOnly = true)
    public List<SalesCanceledItem> findDeductedItemsWithCancel(Instant updatedSince, long afterId, int limit) {
        return salesOrderItemRepository.findDoneWithCancelSince(updatedSince, afterId,
                PageRequest.of(0, limit, Sort.by("id")));
    }

    private SalesOrderItem findItem(Long salesOrderItemId) {
        return salesOrderItemRepository.findById(salesOrderItemId).orElseThrow(() -> itemNotFound(salesOrderItemId));
    }

    private ResponseStatusException itemNotFound(Long salesOrderItemId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "판매 항목을 찾을 수 없습니다: " + salesOrderItemId);
    }

    /** 주문 1건 처리 결과 */
    private enum Outcome { SAVED, CANCEL_UPDATED, UNCHANGED }

    /** 주문 1건 저장. 이미 있으면 재수신으로 보고 취소만 반영한다 */
    private Outcome saveOne(Long storeId, Long integrationId, PosOrder order) {
        SalesOrder existing = salesOrderRepository.findForUpdate(integrationId, order.externalOrderId()).orElse(null);
        if (existing != null) {
            return applyReceivedAgain(existing, order);
        }
        SalesOrder saved = salesOrderRepository.save(SalesOrder.receive(storeId, integrationId, order.externalOrderId(),
                order.orderedAt(), order.orderType(), order.totalAmount(), order.discountAmount(), order.status(),
                order.canceledAt(), order.sourceUpdatedAt(), order.rawPayload()));

        List<PosOrder.Line> lines = order.mergedItems();
        List<SalesOrderItem> items = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            items.add(toItem(storeId, integrationId, saved.getId(), i + 1, lines.get(i)));
        }
        salesOrderItemRepository.saveAll(items);
        return Outcome.SAVED;
    }

    /**
     * 같은 주문을 다시 받았을 때 (이슈 #54 합의 6). 행을 새로 만들거나 고쳐 쓰지 않고 취소 수량만 늘린다.
     *
     * - POS 수정 시각이 저장된 것보다 오래됐거나 같으면 아무것도 하지 않는다
     * - 받은 줄을 같은 줄 기준(메뉴 · 단가 · 옵션 조합 · 줄 유형)으로 저장된 항목에 맞춘다. 줄 순서는 따지지 않는다.
     *   줄 유형 없이 저장된 항목(줄 유형 칸이 생기기 전 판매)은 유형을 빼고 맞춘다
     * - 취소 수량이 늘어난 줄만 반영한다. 같거나 줄어든 값은 무시한다 (같은 취소가 두 번 와도 한 번만 반영)
     * - 저장된 항목과 맞지 않는 줄(메뉴 · 수량이 바뀜)은 반영하지 않고 로그만 남긴다 (기존 행을 고치지 않는다)
     * - 하나라도 늘었으면 주문의 상태 · 취소 시각 · POS 수정 시각을 새 값으로 바꾼다
     * 늘어난 취소 수량만큼의 재고 환원은 재고 쪽(deductForSale)이 CANCEL:{orderItemId}:{누적취소수량} 키로 기록한다.
     */
    private Outcome applyReceivedAgain(SalesOrder existing, PosOrder order) {
        if (existing.isStale(order.sourceUpdatedAt())) {
            return Outcome.UNCHANGED;
        }
        Map<PosOrder.LineKey, SalesOrderItem> stored = salesOrderItemRepository
                .findBySalesOrderIdOrderByLineNo(existing.getId()).stream()
                .collect(Collectors.toMap(this::keyOf, item -> item, (a, b) -> a));

        boolean changed = false;
        for (PosOrder.Line line : order.mergedItems()) {
            PosOrder.LineKey key = PosOrder.LineKey.of(line);
            SalesOrderItem item = stored.getOrDefault(key, stored.get(key.withoutOrderType()));
            if (item == null || item.getQuantity() != line.quantity()) {
                log.warn("재수신 주문의 줄이 저장된 항목과 맞지 않아 반영하지 않음: salesOrderId={}, posMenuCode={}",
                        existing.getId(), line.posMenuCode());
                continue;
            }
            if (line.canceledQuantity() > item.getCanceledQuantity()) {
                item.increaseCanceledQuantity(line.canceledQuantity());
                changed = true;
            }
        }
        if (!changed) {
            return Outcome.UNCHANGED;
        }
        existing.applyCancel(order.status(), order.canceledAt(), order.sourceUpdatedAt());
        return Outcome.CANCEL_UPDATED;
    }

    /** 저장된 항목의 같은 줄 기준 (PosOrder.LineKey 와 같은 모양) */
    private PosOrder.LineKey keyOf(SalesOrderItem item) {
        List<PosOrder.Option> options = item.getOptions().stream()
                .map(o -> new PosOrder.Option(o.code(), o.name(), o.qty(), o.price()))
                .toList();
        return PosOrder.LineKey.of(item.getPosMenuCode(), item.getUnitPrice(), options, item.getOrderType());
    }

    /**
     * 합친 줄 → 판매 항목. resolve 로 메뉴 · 옵션의 앱 메뉴 번호를 채운다 (MAPPED 일 때만, 나머지는 null).
     * 차감 여부(EXCLUDED → SKIPPED, UNMAPPED → NEEDS_FIX)는 재고 쪽이 resolve 를 다시 불러 판단한다.
     * 메뉴 연결은 POS 연동마다 따로 있어서 판매를 받은 integrationId 로 찾는다.
     * 연결되지 않은 코드는 판매 당시 이름으로 미연결 행을 추가한다: POS 메뉴 목록에 없는 코드도 화면에서 연결할 수 있게 (PR #95 리뷰)
     */
    private SalesOrderItem toItem(Long storeId, Long integrationId, Long salesOrderId, int lineNo, PosOrder.Line line) {
        List<String> optionCodes = line.options().stream().map(PosOrder.Option::code).toList();
        ResolvedMenu resolved = menuService.resolve(storeId, integrationId, line.posMenuCode(), optionCodes);
        addUnmapped(storeId, integrationId, line, resolved);
        Map<String, Long> optionMenuIds = resolved.options().stream()
                .filter(o -> o.menuId() != null)
                .collect(Collectors.toMap(ResolvedMenu.ResolvedOption::posOptionCode,
                        ResolvedMenu.ResolvedOption::menuId, (a, b) -> a));

        List<SalesOrderItemOption> options = line.options().stream()
                .map(o -> new SalesOrderItemOption(o.code(), o.name(), o.qty(), o.price(), optionMenuIds.get(o.code())))
                .toList();
        return SalesOrderItem.create(storeId, salesOrderId, lineNo, line.posMenuCode(), resolved.menuId(),
                line.menuName(), line.quantity(), line.canceledQuantity(), line.unitPrice(), line.discountAmount(), options,
                line.orderType());
    }

    /** resolve 결과가 UNMAPPED 인 메뉴 · 옵션만 연결 행을 추가한다 (이미 있으면 그대로). resolve 는 넘긴 옵션 코드 순서로 돌려준다 */
    private void addUnmapped(Long storeId, Long integrationId, PosOrder.Line line, ResolvedMenu resolved) {
        if (resolved.status() == PosMappingStatus.UNMAPPED) {
            posMenuMappingService.addUnmappedIfAbsent(storeId, integrationId, line.posMenuCode(), "", line.menuName());
        }
        for (int i = 0; i < line.options().size(); i++) {
            if (resolved.options().get(i).status() == PosMappingStatus.UNMAPPED) {
                PosOrder.Option option = line.options().get(i);
                posMenuMappingService.addUnmappedIfAbsent(storeId, integrationId, line.posMenuCode(), option.code(), option.name());
            }
        }
    }
}
