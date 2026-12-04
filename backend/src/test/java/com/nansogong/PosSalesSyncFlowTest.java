package com.nansogong;

import com.nansogong.dto.PosOrder;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.PosOrderClient;
import com.nansogong.service.PosSalesSyncService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 토스 조회 결과가 판매 DB에 저장되고 모든 페이지 뒤에만 완료일이 남는 흐름. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PosSalesSyncFlowTest {
    @Autowired PosSalesSyncService sync;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired IntegrationRepository integrations;
    @Autowired SalesOrderRepository sales;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean PosOrderClient orders;

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Test
    void 모든_페이지를_저장한_뒤_완료일을_기록하고_재수집은_중복되지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "42", "test/ref"));
        var first = new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), List.of(), "next");
        var last = new PosOrderClient.Page(List.of(), List.of(), null);
        when(orders.fetch(eq("42"), any(), any(), eq(null))).thenReturn(first);
        when(orders.fetch(eq("42"), any(), any(), eq("next"))).thenReturn(last);

        sync.sync(storeId, integration.getId());
        clearCompleteThrough(integration.getId());   // 같은 범위를 다시 받게 해서 재수신을 확인한다
        sync.sync(storeId, integration.getId());

        assertThat(sales.findAll()).filteredOn(o -> o.getIntegrationId().equals(integration.getId())).hasSize(1);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough())
                .contains(LocalDate.now(KST).minusDays(1));
        verify(orders, times(2)).fetch(eq("42"), isNull(), any(), eq(null));
    }

    @Test
    void 완료일이_있으면_그다음_날부터_읽고_이미_어제까지면_조회하지_않는다() {
        Long storeId = store();
        LocalDate today = LocalDate.now(KST);
        Integration connected = Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "44", "test/ref");
        connected.recordSalesCompleteThrough(today.minusDays(3));
        Integration integration = integrations.save(connected);
        when(orders.fetch(eq("44"), any(), any(), any())).thenReturn(new PosOrderClient.Page(List.of(), List.of(), null));

        sync.sync(storeId, integration.getId());
        sync.sync(storeId, integration.getId());

        verify(orders, times(1)).fetch("44", today.minusDays(2).atStartOfDay(KST).toInstant(),
                today.atStartOfDay(KST).toInstant(), null);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).contains(today.minusDays(1));
    }

    @Test
    void 다음_페이지가_실패하면_완료일을_기록하지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "43", "test/ref"));
        when(orders.fetch(eq("43"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), List.of(), "next"));
        when(orders.fetch(eq("43"), any(), any(), eq("next"))).thenThrow(new IllegalStateException("unavailable"));

        assertThatThrownBy(() -> sync.sync(storeId, integration.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).isEmpty();
    }

    @Test
    void 바꾸지_못한_주문이_있으면_나머지_페이지는_저장하고_완료일만_기록하지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "45", "test/ref"));
        PosOrder later = order("O-" + UUID.randomUUID());
        when(orders.fetch(eq("45"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(List.of(), List.of("O-bad"), "next"));
        when(orders.fetch(eq("45"), any(), any(), eq("next")))
                .thenReturn(new PosOrderClient.Page(List.of(later), List.of(), null));

        assertThatThrownBy(() -> sync.sync(storeId, integration.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(sales.findByIntegrationIdAndExternalOrderId(integration.getId(), later.externalOrderId())).isPresent();
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).isEmpty();
    }

    @Test
    void 수집_중_연동을_해제하면_다음_페이지를_읽지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "46", "test/ref"));
        when(orders.fetch(eq("46"), any(), any(), eq(null))).thenAnswer(call -> {
            Integration current = integrations.findById(integration.getId()).orElseThrow();
            current.disconnect();
            integrations.save(current);
            return new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), List.of(), "next");
        });

        assertThatThrownBy(() -> sync.sync(storeId, integration.getId())).isInstanceOf(IllegalStateException.class);
        verify(orders, never()).fetch(eq("46"), any(), any(), eq("next"));
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).isEmpty();
    }

    private void clearCompleteThrough(Long integrationId) {
        jdbc.update("UPDATE integration SET sync_state = sync_state - 'order' WHERE integration_id = ?", integrationId);
    }

    private Long store() {
        Member member = members.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000"));
        return stores.save(Store.create(member.getId(), "%09d1".formatted(member.getId()), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private static PosOrder order(String id) {
        Instant now = Instant.now();
        return new PosOrder(id, now.minusSeconds(3600), SalesOrderType.TAKEOUT, SalesOrderStatus.COMPLETED,
                new BigDecimal("4500"), BigDecimal.ZERO, null, now, Map.of("id", id),
                List.of(new PosOrder.Line("아메리카노", "아메리카노", 1, 0, new BigDecimal("4500"), BigDecimal.ZERO, List.of())));
    }
}
