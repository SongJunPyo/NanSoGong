package com.nansogong.agent;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionChangeSource;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.model.SuggestionUrgency;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import com.nansogong.service.AgentSuggestionService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 재고 부족 알림 저장 · 만료 (#142 Step 1): AgentSuggestionService.saveStockAlert · expireStockAlert.
 * 예) 우유(기준 19,200ml) 18,000ml → 주의 알림, 다음 시간 9,000ml → 그대로, 0 → 긴급 새 버전, 입고 → 만료.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentStockAlertSaveTest {

    @Autowired AgentSuggestionService agentSuggestionService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    static final Long MILK = 9001L;
    Long storeId, otherStoreId;

    @BeforeEach
    void setUp() {
        storeId = newStore();
        otherStoreId = newStore();
    }

    private Long newStore() {
        Long owner = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "알림카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long save(Long store, SuggestionUrgency urgency, String estimated) {
        return agentSuggestionService.saveStockAlert(store, MILK, urgency, "우유 부족", "추정 재고 " + estimated + "ml · 기준 19200ml",
                Map.of("itemId", MILK, "itemName", "우유", "unit", "ML", "estimatedQty", estimated, "reorderPoint", "19200"),
                Map.of("source", "SERVER_RULE"));
    }

    /** 소진 예상일을 담은 알림 (#118). depletion 이 null 이면 payload 에 소진 예상일 칸이 없다 */
    private Long saveWithDepletion(SuggestionUrgency urgency, String depletion) {
        Map<String, Object> payload = new java.util.HashMap<>(Map.of("itemId", MILK, "itemName", "우유", "unit", "ML"));
        payload.put("expectedDepletionDate", depletion);
        return agentSuggestionService.saveStockAlert(storeId, MILK, urgency, "우유 부족", "추정 재고", payload, Map.of("source", "SERVER_RULE"));
    }

    private List<Suggestion> versions(Long store) {
        entityManager.flush();
        entityManager.clear();
        return suggestionRepository.findAll().stream()
                .filter(s -> s.getStoreId().equals(store) && s.getWorkflowKey().equals("STOCK_ALERT:" + MILK))
                .sorted((a, b) -> Integer.compare(a.getVersion(), b.getVersion()))
                .toList();
    }

    @Test
    void 첫_부족이면_검토_대기_알림_1번_버전을_만든다() {
        Long id = save(storeId, SuggestionUrgency.WARNING, "18000");

        List<Suggestion> all = versions(storeId);
        assertThat(all).hasSize(1);
        Suggestion s = all.get(0);
        assertThat(s.getId()).isEqualTo(id);
        assertThat(s.getSuggestionType()).isEqualTo(SuggestionType.STOCK_ALERT);
        assertThat(s.getVersion()).isEqualTo(1);
        assertThat(s.getParentSuggestionId()).isNull();
        assertThat(s.getStatus()).isEqualTo(SuggestionStatus.PENDING);
        assertThat(s.getUrgency()).isEqualTo(SuggestionUrgency.WARNING);
        assertThat(s.getChangeSource()).isEqualTo(SuggestionChangeSource.AI_GENERATED);
        assertThat(s.getTitle()).isEqualTo("우유 부족");
        assertThat(s.getPayload()).containsEntry("estimatedQty", "18000");
        assertThat(s.getEvidence()).containsEntry("source", "SERVER_RULE");
        assertThat(s.getGenerationContext()).isNull();
    }

    @Test
    void 긴급도가_같으면_숫자가_바뀌어도_새_버전을_만들지_않는다() {
        Long first = save(storeId, SuggestionUrgency.WARNING, "18000");
        Long again = save(storeId, SuggestionUrgency.WARNING, "9000");

        assertThat(again).isEqualTo(first);
        List<Suggestion> all = versions(storeId);
        assertThat(all).hasSize(1);
        assertThat(all.get(0).getPayload()).containsEntry("estimatedQty", "18000");   // 처음 판단한 때의 숫자 그대로
    }

    @Test
    void 긴급도가_바뀌면_새_버전을_만들고_이전_버전은_대체된다() {
        Long first = save(storeId, SuggestionUrgency.WARNING, "18000");
        Long urgent = save(storeId, SuggestionUrgency.URGENT, "0");

        List<Suggestion> all = versions(storeId);
        assertThat(all).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.SUPERSEDED, SuggestionStatus.PENDING);
        Suggestion v2 = all.get(1);
        assertThat(v2.getId()).isEqualTo(urgent);
        assertThat(v2.getVersion()).isEqualTo(2);
        assertThat(v2.getParentSuggestionId()).isEqualTo(first);
        assertThat(v2.getUrgency()).isEqualTo(SuggestionUrgency.URGENT);
        assertThat(v2.getChangeSource()).isEqualTo(SuggestionChangeSource.REANALYZED);
    }

    @Test
    void 소진_예상일이_당겨지면_긴급도가_같아도_새_버전이고_미뤄지면_그대로다() {
        Long first = saveWithDepletion(SuggestionUrgency.WARNING, "2026-12-10");
        assertThat(saveWithDepletion(SuggestionUrgency.WARNING, "2026-12-12")).isEqualTo(first);   // 미뤄짐 → 그대로
        assertThat(saveWithDepletion(SuggestionUrgency.WARNING, null)).isEqualTo(first);           // 모르게 됨 → 그대로
        assertThat(saveWithDepletion(SuggestionUrgency.WARNING, "2026-12-10")).isEqualTo(first);   // 같음 → 그대로

        Long earlier = saveWithDepletion(SuggestionUrgency.WARNING, "2026-12-08");                  // 당겨짐 → 새 버전
        assertThat(earlier).isNotEqualTo(first);
        List<Suggestion> all = versions(storeId);
        assertThat(all).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.SUPERSEDED, SuggestionStatus.PENDING);
        assertThat(all.get(1).getPayload()).containsEntry("expectedDepletionDate", "2026-12-08");
    }

    @Test
    void 소진_예상일이_없던_알림에_처음_생기면_새_버전이다() {
        Long first = save(storeId, SuggestionUrgency.WARNING, "18000");   // #118 전 알림 (소진 예상일 칸 없음)
        assertThat(saveWithDepletion(SuggestionUrgency.WARNING, "2026-12-10")).isNotEqualTo(first);
        assertThat(versions(storeId)).hasSize(2);
    }

    @Test
    void 부족이_풀리면_결정_전_알림을_만료하고_다시_부족하면_새_버전을_만든다() {
        save(storeId, SuggestionUrgency.WARNING, "18000");

        assertThat(agentSuggestionService.expireStockAlert(storeId, MILK)).isEqualTo(1);
        assertThat(versions(storeId)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.EXPIRED);
        assertThat(agentSuggestionService.expireStockAlert(storeId, MILK)).isZero();   // 닫을 알림이 없으면 0

        save(storeId, SuggestionUrgency.WARNING, "15000");   // 같은 긴급도라도 새 부족
        assertThat(versions(storeId)).extracting(Suggestion::getStatus)
                .containsExactly(SuggestionStatus.EXPIRED, SuggestionStatus.PENDING);
    }

    @Test
    void 확인한_알림은_그대로_두고_만료_버전을_덧붙여_부족_구간을_닫는다() {
        Long id = save(storeId, SuggestionUrgency.WARNING, "18000");
        entityManager.flush();
        jdbc.update("update suggestion set status = 'ACKNOWLEDGED' where suggestion_id = ?", id);
        entityManager.clear();

        // #404: 다시 부족해지면 새 알림이 생기게 구간을 닫는다. 닫힌 뒤에는 다시 닫지 않는다
        assertThat(agentSuggestionService.expireStockAlert(storeId, MILK)).isEqualTo(1);
        assertThat(agentSuggestionService.expireStockAlert(storeId, MILK)).isZero();
        assertThat(versions(storeId)).extracting(Suggestion::getStatus)
                .containsExactly(SuggestionStatus.ACKNOWLEDGED, SuggestionStatus.EXPIRED);
    }

    @Test
    void 매장마다_따로_센다() {
        save(storeId, SuggestionUrgency.WARNING, "18000");
        save(otherStoreId, SuggestionUrgency.URGENT, "0");

        assertThat(versions(storeId)).extracting(Suggestion::getUrgency).containsExactly(SuggestionUrgency.WARNING);
        assertThat(versions(otherStoreId)).extracting(Suggestion::getVersion).containsExactly(1);
        agentSuggestionService.expireStockAlert(otherStoreId, MILK);
        assertThat(versions(storeId)).extracting(Suggestion::getStatus).containsExactly(SuggestionStatus.PENDING);
    }
}
