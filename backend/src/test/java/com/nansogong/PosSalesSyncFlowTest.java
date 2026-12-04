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
    @MockitoBean PosOrderClient orders;

    @Test
    void 모든_페이지를_저장한_뒤_완료일을_기록하고_재수집은_중복되지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "42", "test/ref"));
        var first = new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), "next");
        var last = new PosOrderClient.Page(List.of(), null);
        when(orders.fetch(eq("42"), any(), eq(null))).thenReturn(first);
        when(orders.fetch(eq("42"), any(), eq("next"))).thenReturn(last);

        sync.sync(storeId, integration.getId());
        sync.sync(storeId, integration.getId());

        assertThat(sales.findByIntegrationIdAndExternalOrderId(integration.getId(), first.orders().getFirst().externalOrderId())).isPresent();
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough())
                .contains(LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1));
    }

    @Test
    void 다음_페이지가_실패하면_완료일을_기록하지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "43", "test/ref"));
        when(orders.fetch(eq("43"), any(), eq(null))).thenReturn(new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), "next"));
        when(orders.fetch(eq("43"), any(), eq("next"))).thenThrow(new IllegalStateException("unavailable"));

        assertThatThrownBy(() -> sync.sync(storeId, integration.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).isEmpty();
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
