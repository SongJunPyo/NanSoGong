package com.nansogong;

import com.nansogong.dto.InventoryStockAdjustmentRequest;
import com.nansogong.dto.InventoryStockCountRequest;
import com.nansogong.model.InventoryAdjustmentType;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.model.SuggestionUrgency;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import com.nansogong.service.InventoryCountReminderService;
import com.nansogong.service.InventoryStockAlertService;
import com.nansogong.service.InventoryStockService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 주간 재고 정비 알림 (UF-11 1단계): 매장마다 한 주에 하나, 셀 품목을 골라 담고, 다음 주 알림이 지난주 알림을 닫는다.
 * 예) 우유(부족) · 원두(음수) · 컵(10일 전 초기 재고) · 시럽(어제 실사, 넉넉) · 연유(초기 재고 없음)
 *     → 원두 · 우유 · 컵 3개, 시럽 · 연유는 빠진다
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class InventoryCountReminderFlowTest {

    @Autowired InventoryCountReminderService inventoryCountReminderService;
    @Autowired InventoryStockAlertService inventoryStockAlertService;
    @Autowired InventoryStockService inventoryStockService;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;

    Long memberId, storeId;
    int storeSeq;
    Instant now = Instant.now();
    /** 이번 주 정비 주의 월요일 (지금 기준) */
    LocalDate thisWeek;

    @BeforeEach
    void setUp() {
        memberId = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = store(memberId, "정비카페");
        var at = now.atZone(ZoneId.of("Asia/Seoul"));
        LocalDate monday = at.toLocalDate().with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
        thisWeek = at.toLocalDateTime().isBefore(monday.atTime(9, 0)) ? monday.minusWeeks(1) : monday;
    }

    private Long store(Long owner, String name) {
        return storeRepository.save(Store.create(owner, "%09d%d".formatted(owner, ++storeSeq), name, "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long item(Long store, String name, String reorderPoint) {
        InventoryItem item = inventoryItemRepository.save(
                InventoryItem.create(store, name, ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000")));
        if (reorderPoint != null) {
            item.applyPolicy(new BigDecimal(reorderPoint), null, Map.of("method", "test"));
        }
        inventoryItemRepository.flush();
        return item.getId();
    }

    private void initial(Long store, Long itemId, String qty, Duration ago) {
        inventoryStockService.setInitialStock(memberId, store, itemId,
                new InventoryStockCountRequest(new BigDecimal(qty), OffsetDateTime.now().minus(ago), null));
    }

    private List<Suggestion> reminders(Long store) {
        entityManager.flush();
        entityManager.clear();
        return suggestionRepository.findAll().stream()
                .filter(s -> s.getStoreId().equals(store) && s.getWorkflowKey().startsWith("STOCK_COUNT:"))
                .sorted(Comparator.comparing(Suggestion::getId))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Suggestion reminder) {
        return (List<Map<String, Object>>) reminder.getPayload().get("items");
    }

    @Test
    void 셀_품목을_골라_이번_주_알림을_하나_만든다() {
        Long milk = item(storeId, "우유", "19200");
        initial(storeId, milk, "10000", Duration.ofDays(1));                 // 부족
        Long beans = item(storeId, "원두", null);
        initial(storeId, beans, "1000", Duration.ofDays(2));
        inventoryStockService.recordAdjustment(memberId, storeId, beans,     // 음수
                new InventoryStockAdjustmentRequest(InventoryAdjustmentType.DISPOSAL, new BigDecimal("1500"),
                        OffsetDateTime.now().minusDays(1), null), UUID.randomUUID().toString());
        Long cup = item(storeId, "컵", null);
        initial(storeId, cup, "500", Duration.ofDays(10));                   // 10일째 안 셈
        Long syrup = item(storeId, "시럽", "100");
        initial(storeId, syrup, "5000", Duration.ofDays(1));                 // 어제 셈 · 넉넉
        item(storeId, "연유", null);                                          // 초기 재고 없음
        Long old = item(storeId, "사용 중지 품목", null);
        initial(storeId, old, "5", Duration.ofDays(30));
        inventoryItemRepository.findById(old).orElseThrow().deactivate();
        entityManager.flush();

        assertThat(inventoryCountReminderService.refresh(storeId, now)).isTrue();

        List<Suggestion> reminders = reminders(storeId);
        assertThat(reminders).hasSize(1);
        Suggestion reminder = reminders.get(0);
        assertThat(reminder.getWorkflowKey()).isEqualTo("STOCK_COUNT:" + thisWeek);
        assertThat(reminder.getSuggestionType()).isEqualTo(SuggestionType.STOCK_ALERT);
        assertThat(reminder.getUrgency()).isEqualTo(SuggestionUrgency.NORMAL);
        assertThat(reminder.getStatus()).isEqualTo(SuggestionStatus.PENDING);
        assertThat(reminder.getBusinessDate()).isEqualTo(thisWeek);
        assertThat(reminder.getTitle()).isEqualTo("이번 주 재고 정비할 시간이에요");
        assertThat(reminder.getSummary()).isEqualTo("추정 재고와 실제 수량이 다를 수 있는 품목 3개만 확인하면 돼요");
        assertThat(reminder.getPayload()).containsEntry("kind", "WEEKLY_COUNT").containsEntry("weekStart", thisWeek.toString())
                .containsEntry("candidateCount", 3);
        assertThat(items(reminder)).extracting(line -> line.get("itemName")).containsExactly("원두", "우유", "컵");
        assertThat(items(reminder)).extracting(line -> line.get("reason")).containsExactly("CHECK_NEEDED", "SHORTAGE", "NOT_COUNTED");
        assertThat(reminder.getEvidence()).containsEntry("source", "SERVER_RULE").containsKey("judgedAt");
    }

    @Test
    void 같은_주에_다시_돌아도_하나고_다음_주_알림이_지난주를_닫는다() {
        Long cup = item(storeId, "컵", null);
        initial(storeId, cup, "500", Duration.ofDays(10));

        assertThat(inventoryCountReminderService.refresh(storeId, now)).isTrue();
        assertThat(inventoryCountReminderService.refresh(storeId, now.plus(Duration.ofMinutes(5)))).isFalse();   // 서버 재시작
        assertThat(reminders(storeId)).hasSize(1);

        assertThat(inventoryCountReminderService.refresh(storeId, now.plus(Duration.ofDays(7)))).isTrue();
        List<Suggestion> reminders = reminders(storeId);
        assertThat(reminders).extracting(Suggestion::getWorkflowKey)
                .containsExactly("STOCK_COUNT:" + thisWeek, "STOCK_COUNT:" + thisWeek.plusWeeks(1));
        assertThat(reminders).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.EXPIRED, SuggestionStatus.PENDING);
    }

    @Test
    void 지난주_결정_전_알림은_모두_닫고_확인한_알림은_그대로_둔다() {
        Long cup = item(storeId, "컵", null);
        initial(storeId, cup, "500", Duration.ofDays(30));
        inventoryCountReminderService.refresh(storeId, now.minus(Duration.ofDays(21)));   // 3주 전
        inventoryCountReminderService.refresh(storeId, now.minus(Duration.ofDays(14)));   // 2주 전 (3주 전을 닫음)
        inventoryCountReminderService.refresh(storeId, now.minus(Duration.ofDays(7)));    // 지난주 (2주 전을 닫음)
        entityManager.flush();
        // 3주 전은 사장님이 확인했고(나중에 생길 확인 처리), 2주 전은 아직 결정 전으로 남아 있었다고 둔다
        jdbc.update("update suggestion set status = 'ACKNOWLEDGED' where store_id = ? and workflow_key = ?", storeId, "STOCK_COUNT:" + thisWeek.minusWeeks(3));
        jdbc.update("update suggestion set status = 'PENDING' where store_id = ? and workflow_key = ?", storeId, "STOCK_COUNT:" + thisWeek.minusWeeks(2));
        entityManager.clear();

        assertThat(inventoryCountReminderService.refresh(storeId, now)).isTrue();

        assertThat(reminders(storeId)).extracting(Suggestion::getStatus).containsExactly(
                SuggestionStatus.ACKNOWLEDGED, SuggestionStatus.EXPIRED, SuggestionStatus.EXPIRED, SuggestionStatus.PENDING);
    }

    @Test
    void 셀_품목이_없어도_알림은_만들고_초기_재고가_없는_매장은_건너뛴다() {
        Long syrup = item(storeId, "시럽", "100");
        initial(storeId, syrup, "5000", Duration.ofHours(3));
        Long emptyStore = store(memberId, "빈카페");
        item(emptyStore, "연유", null);

        assertThat(inventoryCountReminderService.refresh(storeId, now)).isTrue();
        assertThat(inventoryCountReminderService.refresh(emptyStore, now)).isFalse();

        Suggestion reminder = reminders(storeId).get(0);
        assertThat(items(reminder)).isEmpty();
        assertThat(reminder.getSummary()).isEqualTo("꼭 확인할 품목은 없어요. 실제와 달라 보이는 품목만 실사해 주세요");
        assertThat(reminders(emptyStore)).isEmpty();
    }

    @Test
    void 재고_부족_알림_작업은_정비_알림을_닫지_않는다() {
        Long cup = item(storeId, "컵", null);
        initial(storeId, cup, "500", Duration.ofDays(10));
        inventoryCountReminderService.refresh(storeId, now);

        inventoryStockAlertService.refresh(storeId);   // 부족 품목 없음 → 결정 전 STOCK_ALERT:{itemId} 만 닫는다

        assertThat(reminders(storeId)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.PENDING);
    }

    @Test
    void 다른_매장_알림은_건드리지_않는다() {
        Long otherMember = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        Long otherStore = store(otherMember, "옆가게");
        Long otherCup = item(otherStore, "컵", null);
        inventoryStockService.setInitialStock(otherMember, otherStore, otherCup,
                new InventoryStockCountRequest(new BigDecimal("5"), OffsetDateTime.now().minusDays(10), null));
        inventoryCountReminderService.refresh(otherStore, now);

        Long cup = item(storeId, "컵", null);
        initial(storeId, cup, "500", Duration.ofDays(10));
        inventoryCountReminderService.refresh(storeId, now.plus(Duration.ofDays(7)));   // 우리 매장 다음 주

        assertThat(reminders(otherStore)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.PENDING);
        assertThat(reminders(storeId)).hasSize(1);
    }
}
