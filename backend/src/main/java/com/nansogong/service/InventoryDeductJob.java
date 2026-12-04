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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 판매 재고 차감 작업 (구현-3-5). POS 판매 저장(saveOrders)은 PENDING 으로만 두고, 이 작업이 모아서 차감한다.
 * - 1분마다: PENDING 차감 + 차감 끝난 판매의 늘어난 취소 환원
 * - 1시간마다: NEEDS_FIX 전부 다시 시도 (메뉴 연결 · 레시피를 고쳤으면 그때 차감된다)
 * 판매 항목마다 따로 커밋한다: 한 줄이 실패해도 나머지는 계속하고, 실패한 줄은 상태가 그대로라 다음 회차에 다시 한다.
 * 대상은 모두 번호 순 커서로 넘겨 본다: 앞쪽에 실패 · 미수정 항목이 쌓여도 뒤의 항목이 밀려나지 않는다.
 *
 * app.inventory.deduct-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml · AppProperties.Inventory,
 * 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.deduct-job-enabled", havingValue = "true", matchIfMissing = true)
public class InventoryDeductJob {

    /** 한 회차에 처리하는 최대 개수 */
    static final int BATCH_SIZE = 200;
    /** 취소 환원 후보를 찾는 기간: 판매 항목이 이 기간 안에 바뀐 것 (서버가 이보다 오래 멈추면 놓친다). 이 안의 후보는 끝까지 넘겨 본다 */
    static final Duration CANCEL_LOOKBACK = Duration.ofDays(7);

    private final SalesService salesService;
    private final InventoryDeductService inventoryDeductService;
    private final InventoryTransactionRepository inventoryTransactionRepository;
    /**
     * 주문 시각이 아직 안 온 판매 항목 → 그 주문 시각 (#345). 그 시각 전에는 다시 열어 보지 않는다:
     * 미래 판매가 수만 건 쌓여도 회차마다 건마다 트랜잭션을 열지 않게. 서버마다 따로 갖고, 재시작하면 한 번 다시 채운다
     */
    private final Map<Long, Instant> waitingUntil = new ConcurrentHashMap<>();

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Seoul")
    @SchedulerLock(name = "inventoryDeductSales", lockAtMostFor = "PT5M")
    public void deductSales() {
        deductPending();
        applyCancels();
    }

    @Scheduled(cron = "0 30 * * * *", zone = "Asia/Seoul")
    @SchedulerLock(name = "inventoryRetryNeedsFix", lockAtMostFor = "PT10M")
    public void retryNeedsFix() {
        retryNeedsFix(BATCH_SIZE);
    }

    /** PENDING 을 오래된 것(번호 순)부터 BATCH_SIZE 건 처리한다. 계속 실패하는 항목은 건너뛰고 뒤의 항목을 처리한다 */
    int deductPending() {
        return deductPending(BATCH_SIZE);
    }

    /** (public: 흐름 테스트가 작은 pageSize 로 부른다) */
    public int deductPending(int pageSize) {
        return run("차감", SalesDeductStatus.PENDING, pageSize, BATCH_SIZE);
    }

    /**
     * NEEDS_FIX 를 번호 순으로 끝까지 넘겨 보며 다시 시도한다. 고치지 않은 항목이 앞에 많아도
     * 뒤의(다른 매장 것 포함) 고친 항목이 차감된다. (public: 흐름 테스트가 작은 pageSize 로 부른다)
     */
    public int retryNeedsFix(int pageSize) {
        return run("NEEDS_FIX 재시도", SalesDeductStatus.NEEDS_FIX, pageSize, Integer.MAX_VALUE);
    }

    int applyCancels() {
        return applyCancels(BATCH_SIZE);
    }

    /**
     * 차감 끝난 판매 중 아직 반영하지 않은 취소만 환원한다. 이미 반영한 것은 키로 한 번에 확인해 잠그지 않고 건너뛴다.
     * 후보를 번호 순으로 pageSize 개씩 끝까지 넘겨 본다: 앞쪽 후보가 모두 반영된 것이어도 뒤의 새 취소를 놓치지 않는다.
     * 한 회차에 환원하는 것은 BATCH_SIZE 건까지이고, 남은 것은 다음 회차에 한다. (public: 흐름 테스트가 작은 pageSize 로 부른다)
     *
     * @return 환원 행을 새로 쓴 판매 항목 수
     */
    public int applyCancels(int pageSize) {
        Instant since = Instant.now().minus(CANCEL_LOOKBACK);
        int applied = 0;
        long afterId = 0;
        while (applied < BATCH_SIZE) {
            List<SalesCanceledItem> page = salesService.findDeductedItemsWithCancel(since, afterId, pageSize);
            if (page.isEmpty()) {
                break;
            }
            Set<String> recorded = new HashSet<>(inventoryTransactionRepository.findIdempotencyKeysIn(
                    page.stream().map(InventoryDeductJob::cancelKey).toList()));
            for (SalesCanceledItem c : page) {
                if (applied >= BATCH_SIZE) {
                    break;
                }
                if (recorded.contains(cancelKey(c))) {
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
            if (page.size() < pageSize) {
                break;
            }
            afterId = page.getLast().salesOrderItemId();
        }
        if (applied > 0) {
            log.info("취소 환원: {}건", applied);
        }
        return applied;
    }

    private static String cancelKey(SalesCanceledItem c) {
        return InventoryTransaction.cancelKey(c.salesOrderItemId(), c.canceledQuantity());
    }

    /**
     * status 인 판매 항목을 번호 순으로 pageSize 개씩 넘겨 가며 차감한다. 예외 없이 처리한 것이 maxHandled 건이 되면 멈춘다.
     * 예외가 난 항목 · 주문 시각이 아직 안 온 항목(#345)은 상태가 그대로라 다음 회차에 다시 하고, 이번 회차는 그 뒤의 항목으로 넘어간다.
     * 둘 다 처리 개수에 세지 않는다.
     *
     * @return 차감 완료(DONE)된 건수
     */
    private int run(String label, SalesDeductStatus status, int pageSize, int maxHandled) {
        int handled = 0;
        int failed = 0;
        int done = 0;
        int waiting = 0;
        long afterId = 0;
        while (handled < maxHandled) {
            List<Long> ids = salesService.findItemIdsByDeductStatus(status, afterId, pageSize);
            if (ids.isEmpty()) {
                break;
            }
            for (Long id : ids) {
                if (handled >= maxHandled) {
                    break;
                }
                Instant until = waitingUntil.get(id);
                if (until != null && until.isAfter(Instant.now())) {
                    waiting++;
                    continue;
                }
                try {
                    InventoryDeductService.DeductResult result = inventoryDeductService.deduct(id);
                    if (result.waiting()) {
                        waitingUntil.put(id, result.waitUntil());
                        waiting++;
                        continue;   // 주문 시각 전: 처리 개수에 세지 않고 뒤의 항목으로 넘어간다 (미래 판매가 앞에 쌓여도 밀리지 않게)
                    }
                    waitingUntil.remove(id);
                    if (result.status() == SalesDeductStatus.DONE) {
                        done++;
                    }
                    handled++;
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("판매 재고 {} 실패: salesOrderItemId={}", label, id, e);
                }
            }
            if (ids.size() < pageSize) {
                break;
            }
            afterId = ids.getLast();
        }
        if (handled + failed > 0) {
            log.info("판매 재고 {}: 처리 {}건 (차감 완료 {}건), 실패 {}건, 주문 시각 전 {}건", label, handled, done, failed, waiting);
        }
        return done;
    }
}
