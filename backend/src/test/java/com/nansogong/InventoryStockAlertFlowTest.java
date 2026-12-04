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
import com.nansogong.service.InventoryStockAlertService;
import com.nansogong.service.InventoryStockService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 재고 부족 알림 (#142 Step 2): 재고 현황 상태 → 알림 저장 · 만료.
 * 예) 우유 기준 19,200ml: 40,000 → 알림 없음 / 18,000 → 주의 / 9,000 → 그대로 / 0 → 긴급 새 버전 / 실사 50,000 → 만료
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class InventoryStockAlertFlowTest {

    @Autowired InventoryStockAlertService inventoryStockAlertService;
    @Autowired InventoryStockService inventoryStockService;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired EntityManager entityManager;
    @Autowired WebApplicationContext context;

    Long memberId, storeId;
    /** 기록 시각: 초기 재고 5시간 전부터 1분씩 뒤로 (모두 과거, 순서대로) */
    OffsetDateTime clock = OffsetDateTime.now().minusHours(5);

    @BeforeEach
    void setUp() {
        memberId = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "알림카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long item(String name, String initialQty, String reorderPoint, String targetQty) {
        InventoryItem item = inventoryItemRepository.save(
                InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000")));
        if (reorderPoint != null) {
            item.applyPolicy(new BigDecimal(reorderPoint), targetQty == null ? null : new BigDecimal(targetQty), Map.of("method", "test"));
        }
        inventoryItemRepository.flush();
        inventoryStockService.setInitialStock(memberId, storeId, item.getId(),
                new InventoryStockCountRequest(new BigDecimal(initialQty), next(), null));
        return item.getId();
    }

    private OffsetDateTime next() {
        clock = clock.plusMinutes(1);
        return clock;
    }

    private void dispose(Long itemId, String qty) {
        inventoryStockService.recordAdjustment(memberId, storeId, itemId,
                new InventoryStockAdjustmentRequest(InventoryAdjustmentType.DISPOSAL, new BigDecimal(qty), next(), null),
                UUID.randomUUID().toString());
    }

    private void count(Long itemId, String qty) {
        inventoryStockService.recordCount(memberId, storeId, itemId, new InventoryStockCountRequest(new BigDecimal(qty), next(), null));
    }

    private InventoryStockAlertService.Result refresh() {
        entityManager.flush();
        InventoryStockAlertService.Result result = inventoryStockAlertService.refresh(storeId);
        entityManager.flush();
        entityManager.clear();
        return result;
    }

    private List<Suggestion> alerts(Long itemId) {
        return suggestionRepository.findAll().stream()
                .filter(s -> s.getStoreId().equals(storeId) && s.getWorkflowKey().equals("STOCK_ALERT:" + itemId))
                .sorted(Comparator.comparingInt(Suggestion::getVersion))
                .toList();
    }

    @Test
    void 우유_부족부터_입고까지_알림이_생기고_올라가고_닫힌다() {
        Long milk = item("우유", "40000", "19200", "50000");

        assertThat(refresh().shortage()).isZero();
        assertThat(alerts(milk)).isEmpty();

        dispose(milk, "22000");   // 18,000 ≤ 19,200
        assertThat(refresh().shortage()).isEqualTo(1);
        List<Suggestion> v1 = alerts(milk);
        assertThat(v1).hasSize(1);
        Suggestion warning = v1.get(0);
        assertThat(warning.getSuggestionType()).isEqualTo(SuggestionType.STOCK_ALERT);
        assertThat(warning.getUrgency()).isEqualTo(SuggestionUrgency.WARNING);
        assertThat(warning.getStatus()).isEqualTo(SuggestionStatus.PENDING);
        assertThat(warning.getTitle()).isEqualTo("우유 재고 부족");
        assertThat(warning.getSummary()).isEqualTo("추정 재고 18,000ml · 발주 검토 기준 19,200ml");
        assertThat(warning.getPayload()).containsEntry("itemId", milk.intValue()).containsEntry("itemName", "우유")
                .containsEntry("unit", "ML").containsKeys("estimatedQty", "reorderPoint", "targetQty");
        assertThat(new BigDecimal(warning.getPayload().get("estimatedQty").toString())).isEqualByComparingTo("18000");
        assertThat(new BigDecimal(warning.getPayload().get("targetQty").toString())).isEqualByComparingTo("50000");
        assertThat(warning.getEvidence()).containsEntry("source", "SERVER_RULE").containsEntry("stockStatus", "SHORTAGE")
                .containsEntry("baseType", "INITIAL").containsKeys("baseAt", "lastChangedAt", "judgedAt");

        dispose(milk, "9000");    // 9,000: 긴급도 같음 → 새 버전 없음
        refresh();
        assertThat(alerts(milk)).hasSize(1);

        dispose(milk, "9000");    // 0 → 긴급 새 버전
        refresh();
        List<Suggestion> v2 = alerts(milk);
        assertThat(v2).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.SUPERSEDED, SuggestionStatus.PENDING);
        assertThat(v2.get(1).getUrgency()).isEqualTo(SuggestionUrgency.URGENT);
        assertThat(v2.get(1).getTitle()).isEqualTo("우유 재고 없음");

        count(milk, "50000");     // 입고 · 실사로 해소 → 만료
        InventoryStockAlertService.Result resolved = refresh();
        assertThat(resolved.expired()).isEqualTo(1);
        assertThat(alerts(milk)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.SUPERSEDED, SuggestionStatus.EXPIRED);
    }

    // ---- 확인 · 반려 (#404) ----

    private void decide(Long suggestionId, SuggestionStatus decision) {
        inventoryStockAlertService.decide(memberId, storeId, suggestionId, decision);
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void 확인한_알림은_부족이_풀리기_전까지_다시_만들지_않고_긴급해지면_새로_알린다() {
        Long milk = item("우유", "40000", "19200", "50000");
        dispose(milk, "22000");   // 18,000: 주의
        refresh();
        Long warning = alerts(milk).getLast().getId();

        decide(warning, SuggestionStatus.ACKNOWLEDGED);
        decide(warning, SuggestionStatus.ACKNOWLEDGED);   // 같은 결정을 다시 보내도 그대로
        dispose(milk, "9000");    // 더 줄었지만 긴급도는 같다
        refresh();
        assertThat(alerts(milk)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.ACKNOWLEDGED);

        dispose(milk, "9000");    // 0 → 긴급: 다시 알린다
        refresh();
        List<Suggestion> urgent = alerts(milk);
        assertThat(urgent).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.ACKNOWLEDGED, SuggestionStatus.PENDING);
        assertThat(urgent.getLast().getUrgency()).isEqualTo(SuggestionUrgency.URGENT);

        decide(urgent.getLast().getId(), SuggestionStatus.REJECTED);
        count(milk, "50000");     // 부족이 풀리면 만료 버전으로 구간을 닫는다
        assertThat(refresh().expired()).isEqualTo(1);
        assertThat(alerts(milk)).extracting(Suggestion::getStatus)
                .containsExactly(SuggestionStatus.ACKNOWLEDGED, SuggestionStatus.REJECTED, SuggestionStatus.EXPIRED);
        assertThat(refresh().expired()).isZero();   // 닫힌 구간은 다시 닫지 않는다

        dispose(milk, "32000");   // 다시 부족 → 새 알림
        refresh();
        assertThat(alerts(milk).getLast().getStatus()).isEqualTo(SuggestionStatus.PENDING);
        assertThat(alerts(milk)).hasSize(4);
    }

    @Test
    void 알림_확인_반려는_최신_처리_전_알림만_되고_다른_매장은_403() throws Exception {
        Long milk = item("우유", "40000", "19200", "50000");
        dispose(milk, "22000");
        refresh();
        Long old = alerts(milk).getLast().getId();
        dispose(milk, "18000");   // 0 → 긴급 새 버전
        refresh();
        Long latest = alerts(milk).getLast().getId();

        assertThatThrownBy(() -> inventoryStockAlertService.decide(memberId, storeId, old, SuggestionStatus.ACKNOWLEDGED))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> inventoryStockAlertService.decide(memberId, storeId, latest, SuggestionStatus.APPROVED))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThatThrownBy(() -> inventoryStockAlertService.decide(memberId, storeId, Long.MAX_VALUE, SuggestionStatus.ACKNOWLEDGED))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));

        var mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        String url = "/api/stores/" + storeId + "/inventory-items/stock-alerts/" + latest + "/decisions";
        Long stranger = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0000")).getId();
        mockMvc.perform(post(url).with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"ACKNOWLEDGED\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(url).with(jwt().jwt(j -> j.subject(String.valueOf(memberId))))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"ACKNOWLEDGED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACKNOWLEDGED"));
    }

    @Test
    void 기준이_없어도_재고_0이면_긴급_알림() {
        Long cup = item("컵", "10", null, null);
        dispose(cup, "10");
        refresh();

        List<Suggestion> alerts = alerts(cup);
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).getUrgency()).isEqualTo(SuggestionUrgency.URGENT);
        assertThat(alerts.get(0).getSummary()).isEqualTo("추정 재고 0ml");
        assertThat(alerts.get(0).getPayload()).containsEntry("reorderPoint", null);
    }

    @Test
    void 추정_재고가_음수면_새로_만들지도_닫지도_않는다() {
        Long milk = item("우유", "20000", "19200", null);
        Long cream = item("크림", "1000", "500", null);

        dispose(milk, "1000");     // 19,000 → 알림
        refresh();
        dispose(milk, "20000");    // -1,000 → CHECK_NEEDED: 알림 그대로
        dispose(cream, "1500");    // 처음부터 음수: 알림 안 만듦
        refresh();

        assertThat(alerts(milk)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.PENDING);
        assertThat(alerts(cream)).isEmpty();
    }

    @Test
    void 사용_중지한_품목의_알림은_닫는다() {
        Long milk = item("우유", "10000", "19200", null);
        refresh();
        assertThat(alerts(milk)).hasSize(1);

        inventoryItemRepository.findById(milk).orElseThrow().deactivate();
        assertThat(refresh().expired()).isEqualTo(1);
        assertThat(alerts(milk)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.EXPIRED);
    }

    @Test
    void 업무_키가_다른_재고_알림은_건드리지_않는다() {
        Long milk = item("우유", "10000", "19200", null);
        refresh();
        // 데모 데이터처럼 손으로 넣은 다른 업무 키의 재고 알림
        Suggestion manual = suggestionRepository.save(Suggestion.createByAi(storeId, "stock-alert-demo", 1, null, SuggestionType.STOCK_ALERT,
                1, "베이글 재고 2.7일치", null, Map.of(), Map.of(), null, LocalDate.now(), null));
        count(milk, "50000");
        refresh();

        assertThat(alerts(milk)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.EXPIRED);
        assertThat(suggestionRepository.findById(manual.getId()).orElseThrow().getStatus()).isEqualTo(SuggestionStatus.PENDING);
    }
}
