package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.CouponRedemptionObservationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Date;
import java.time.LocalDate;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 수집 상태 조회가 실패해도 사용 · 성과 수치는 나간다 (#420).
 * 같은 트랜잭션 안에서 실패하면 rollback-only 로 응답 전체가 깨지므로, 실제 커밋 경계를 보려고 테스트 트랜잭션을 쓰지 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class CouponCollectionStatusFailureTest {
    private static final LocalDate DAY = LocalDate.of(2026, 10, 15);

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean CouponRedemptionObservationService observations;

    @Test
    void 수집_상태_조회가_실패하면_그_연동만_UNAVAILABLE이고_수치는_나간다() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Long memberId = members.saveAndFlush(Member.create("f" + UUID.randomUUID().toString().substring(0, 20),
                "hash", "테스트", "01000000000")).getId();
        Long storeId = stores.saveAndFlush(Store.create(memberId, "%09d4".formatted(memberId),
                "수집실패매장", "테스트", LocalDate.of(2020, 1, 1))).getId();
        Long posId = jdbc.queryForObject("""
                INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at)
                VALUES(?,'TOSS_PLACE','CONNECTED',?,'test/ref',now()) RETURNING integration_id
                """, Long.class, storeId, UUID.randomUUID().toString());
        String key = "fail-" + UUID.randomUUID();
        Long suggestion = jdbc.queryForObject("""
                INSERT INTO suggestion(store_id,workflow_key,version,change_source,suggestion_type,urgency_level,priority,title,payload,evidence,status,business_date)
                VALUES(?,?,1,'AI_GENERATED','COUPON','NORMAL',1,'수집 실패 쿠폰','{}','{}','APPROVED',current_date) RETURNING suggestion_id
                """, Long.class, storeId, key);
        Long approval = jdbc.queryForObject("""
                INSERT INTO approval(store_id,suggestion_id,decided_by_member_id,decision,decided_at)
                VALUES(?,?,?,'APPROVED',now()) RETURNING approval_id
                """, Long.class, storeId, suggestion, memberId);
        Long couponId = jdbc.queryForObject("""
                INSERT INTO coupon(store_id,approval_id,integration_id,name,conditions,valid_from,valid_to,issue_qty,usage_limit_qty,pos_sync_status,pos_coupon_code,workflow_key)
                VALUES(?,?,?,'수집 실패 쿠폰','{}'::jsonb,?,?,100,100,'SYNCED',?,?) RETURNING coupon_id
                """, Long.class, storeId, approval, posId, Date.valueOf(DAY), Date.valueOf(DAY), "code-" + key, key);
        doThrow(new DataAccessResourceFailureException("관측 조회 실패"))
                .when(observations).observe(eq(storeId), eq(posId), any(), any(), any());

        String base = "/api/stores/" + storeId + "/coupons";
        mvc.perform(range(get(base + "/" + couponId + "/performance"), memberId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.item.usage.status").value("NO_RECORDS"))
                .andExpect(jsonPath("$.comparison").exists())
                .andExpect(jsonPath("$.collection.integrationId").value(posId))
                .andExpect(jsonPath("$.collection.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.collection.recordedPluginUses").doesNotExist())
                .andExpect(jsonPath("$.collection.missingReasons[0]").value("COLLECTION_STATUS_UNAVAILABLE"));
        mvc.perform(range(get(base), memberId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.coupons.totalElements").value(1))
                .andExpect(jsonPath("$.collections[0].status").value("UNAVAILABLE"));
    }

    private static MockHttpServletRequestBuilder range(MockHttpServletRequestBuilder r, Long memberId) {
        return r.param("from", DAY.toString()).param("to", DAY.toString())
                .with(jwt().jwt(j -> j.subject(memberId.toString())));
    }
}
