package com.nansogong.service;

import com.nansogong.dto.SalesCanceledItem;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.repository.InventoryTransactionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 판매 재고 차감 작업 (구현-3-5). POS 판매 저장(saveOrders)은 PENDING 으로만 두고, 이 작업이 모아서 차감한다.
 * - 1분마다: PENDING 차감 + 차감 끝난 판매의 늘어난 취소 환원
 * - 1시간마다: NEEDS_FIX 다시 시도 (메뉴 연결 · 레시피를 고쳤으면 그때 차감된다)
 * 판매 항목마다 따로 커밋한다: 한 줄이 실패해도 나머지는 계속하고, 실패한 줄은 상태가 그대로라 다음 회차에 다시 한다.
 *
 * app.inventory.deduct-job-enabled=false 면 등록하지 않는다 (테스트: src/test/resources/config/application.yml).
 * TODO: 공용 설정(AppProperties · application.yml)에 이 키를 올릴지 팀과 확인한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.deduct-job-enabled", havingValue = "true", matchIfMissing = true)
public class InventoryDeductJob {

    /** 한 회차에 처리하는 최대 개수 */
    static final int BATCH_SIZE = 200;
    /** 취소 환원 후보를 찾는 기간: 판매 항목이 이 기간 안에 바뀐 것 (서버가 이보다 오래 멈추면 놓친다) */
    static final Duration CANCEL_LOOKBACK = Duration.ofDays(7);

    private final SalesService salesService;
    private final InventoryDeductService inventoryDeductService;
    private final InventoryTransactionRepository inventoryTransactionRepository;

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Seoul")
    @SchedulerLock(name = "inventoryDeductSales", lockAtMostFor = "PT5M")
    public void deductSales() {
        deductPending();
        applyCancels();
    }

    @Scheduled(cron = "0 30 * * * *", zone = "Asia/Seoul")
    @SchedulerLock(name = "inventoryRetryNeedsFix", lockAtMostFor = "PT10M")
    public void retryNeedsFix() {
        run("NEEDS_FIX 재시도", salesService.findItemIdsByDeductStatus(SalesDeductStatus.NEEDS_FIX, false, BATCH_SIZE));
    }

    /** PENDING 을 오래된 것부터 차감한다 */
    int deductPending() {
        return run("차감", salesService.findItemIdsByDeductStatus(SalesDeductStatus.PENDING, true, BATCH_SIZE));
    }

    /** 차감 끝난 판매 중 아직 반영하지 않은 취소만 환원한다. 이미 반영한 것은 키로 확인해 잠그지 않고 건너뛴다 */
    int applyCancels() {
        List<SalesCanceledItem> candidates = salesService.findDeductedItemsWithCancel(
                Instant.now().minus(CANCEL_LOOKBACK), BATCH_SIZE);
        int applied = 0;
        for (SalesCanceledItem c : candidates) {
            if (inventoryTransactionRepository.existsByIdempotencyKey(
                    InventoryTransaction.cancelKey(c.salesOrderItemId(), c.canceledQuantity()))) {
                continue;
            }
            try {
                if (inventoryDeductService.applyCancel(c.salesOrderItemId())) {
                    applied++;
                }
            } catch (RuntimeException e) {
                log.warn("취소 환원 실패: salesOrderItemId={}", c.salesOrderItemId(), e);
            }
        }
        if (applied > 0) {
            log.info("취소 환원: {}건", applied);
        }
        return applied;
    }

    private int run(String label, List<Long> ids) {
        int done = 0;
        for (Long id : ids) {
            try {
                if (inventoryDeductService.deductForSale(id) == SalesDeductStatus.DONE) {
                    done++;
                }
            } catch (RuntimeException e) {
                log.warn("판매 재고 {} 실패: salesOrderItemId={}", label, id, e);
            }
        }
        if (!ids.isEmpty()) {
            log.info("판매 재고 {}: 대상 {}건, 차감 완료 {}건", label, ids.size(), done);
        }
        return done;
    }
}
