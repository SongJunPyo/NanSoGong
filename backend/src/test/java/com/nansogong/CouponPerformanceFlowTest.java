package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.IntegrationCouponCollectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 테스트 장부 → 조회 API. 실제 POS 자동 수집·발행을 검증한 테스트가 아니다. */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class CouponPerformanceFlowTest {
    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @Autowired IntegrationCouponCollectionService collection;
    MockMvc mvc;
    Long memberId, storeId, posId, couponId;
    String base;
    static final LocalDate DAY = LocalDate.of(2026,10,15);
    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    @BeforeEach void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId=member();storeId=store(memberId);posId=integration(storeId);
        couponId=coupon(storeId,posId,LocalDate.of(2026,10,1),LocalDate.of(2026,10,31),"성과 쿠폰","{\"menuIds\":[]}");
        base="/api/stores/"+storeId+"/coupons";
    }
    @Test void noRecordsIsNotZeroEvenWithSyncedPosAndIssueLimit() throws Exception {
        call(range(get(base))).andExpect(status().isOk()).andExpect(jsonPath("$.coupons.totalElements").value(1))
                .andExpect(jsonPath("$.coupons.content[0].coupon.posSyncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.coupons.content[0].usage.status").value("NO_RECORDS"))
                .andExpect(jsonPath("$.coupons.content[0].usage.useCount").doesNotExist())
                .andExpect(jsonPath("$.coupons.content[0].usage.complete").value(false))
                .andExpect(jsonPath("$.coupons.content[0].usage.provenance").value("UNVERIFIED"))
                .andExpect(jsonPath("$.coupons.content[0].usage.issuedCount").doesNotExist())
                .andExpect(jsonPath("$.coupons.content[0].usage.usageRate").doesNotExist())
                // 수신 상태는 collections 로만 본다 (#420)
                .andExpect(jsonPath("$.coupons.content[0].usage.collectionStatus").doesNotExist())
                .andExpect(jsonPath("$.coupons.content[0].usage.missingReasons",not(hasItem("COLLECTION_NOT_CONNECTED"))));
    }
    @Test void collectionStatusSeparatesPluginObservationFromSalesSyncAndUnverifiedEvents() {
        var empty = collection.status(storeId, posId, DAY, DAY);
        assertThat(empty.status()).isEqualTo("NOT_RECEIVED");
        assertThat(empty.complete()).isFalse();
        assertThat(empty.lastReceivedAt()).isNull();
        assertThat(empty.syncedUntil()).isNull();
        assertThat(empty.missingReasons()).contains("NO_RECEIVED_RECORDS", "CANCEL_REFUND_NOT_COLLECTED");

        event(couponId, posId, null, "plugin-order:order-1", "USE", "1000", "5000", at(DAY), null);
        var plugin = collection.status(storeId, posId, DAY, DAY);
        assertThat(plugin.provenance()).isEqualTo("PLUGIN_REPORTED");
        assertThat(plugin.recordedPluginUses()).isEqualTo(1);
        assertThat(plugin.status()).isEqualTo("PARTIAL");
        assertThat(plugin.complete()).isFalse();
        assertThat(plugin.realPosVerified()).isFalse();
        assertThat(plugin.lastReceivedAt()).isNotNull();

        event(couponId, posId, null, "legacy-use", "USE", "1000", "5000", at(DAY), null);
        var mixed = collection.status(storeId, posId, DAY, DAY);
        assertThat(mixed.provenance()).isEqualTo("MIXED");
        assertThat(mixed.otherRecordedEvents()).isEqualTo(1);
        assertThat(mixed.missingReasons()).contains("EVENT_SOURCE_UNVERIFIED");
        assertThat(collection.status(storeId, posId, DAY.plusDays(1), DAY.plusDays(1)).status()).isEqualTo("NOT_RECEIVED");
        assertThatThrownBy(() -> collection.status(storeId, posId + 999999, DAY, DAY)).hasMessageContaining("이 매장의 연동이 아닙니다");
        assertThatThrownBy(() -> collection.status(storeId, posId, DAY.plusDays(1), DAY)).hasMessageContaining("쿠폰 사용 조회 기간");
    }
    @Test void performanceApisCarryCollectionStatusSeparatingNotReceivedFromRealZero() throws Exception {
        // 기록 없음: 사용 수치 null + 연동 수신 상태 NOT_RECEIVED. 판매 last_synced_at 이 있어도 완료로 보지 않는다.
        detail().andExpect(status().isOk())
                .andExpect(jsonPath("$.item.usage.useCount").doesNotExist())
                .andExpect(jsonPath("$.collection.integrationId").value(posId))
                .andExpect(jsonPath("$.collection.status").value("NOT_RECEIVED"))
                .andExpect(jsonPath("$.collection.complete").value(false))
                .andExpect(jsonPath("$.collection.syncedUntil").doesNotExist())
                .andExpect(jsonPath("$.collection.missingReasons",hasItem("NO_RECEIVED_RECORDS")));
        call(range(get(base))).andExpect(status().isOk())
                .andExpect(jsonPath("$.collections.length()").value(1))
                .andExpect(jsonPath("$.collections[0].integrationId").value(posId))
                .andExpect(jsonPath("$.collections[0].status").value("NOT_RECEIVED"));

        // 받은 사용을 전부 취소: 실제 0건이고 수신 상태는 PARTIAL (취소 수집은 아직 지원하지 않음)
        Long order=order(DAY,5000), use=event(couponId,posId,order,"plugin-order:t-1","USE","1000","5000",at(DAY),null);
        event(couponId,posId,order,"cancel-t-1","CANCEL","-1000","5000",at(DAY),use);
        detail().andExpect(jsonPath("$.item.usage.useCount").value(0))
                .andExpect(jsonPath("$.collection.status").value("PARTIAL"))
                .andExpect(jsonPath("$.collection.provenance").value("MIXED"))
                .andExpect(jsonPath("$.collection.cancelSupported").value(false))
                .andExpect(jsonPath("$.collection.lastReceivedAt").isNotEmpty())
                .andExpect(jsonPath("$.collection.missingReasons",hasItem("CANCEL_REFUND_NOT_COLLECTED")));
    }
    @Test void otherCouponUseOnSamePosIsPartialButNotZeroForThisCoupon() throws Exception {
        // collection 은 연동별: 같은 POS 의 다른 쿠폰만 쓰였으면 이 쿠폰은 NO_RECORDS + PARTIAL. 0건으로 확정하지 않는다.
        Long other=coupon(storeId,posId,DAY,DAY,"같은 POS 다른 쿠폰","{}");
        event(other,posId,null,"plugin-order:t-other","USE","1000","5000",at(DAY),null);
        detail().andExpect(status().isOk())
                .andExpect(jsonPath("$.item.usage.status").value("NO_RECORDS"))
                .andExpect(jsonPath("$.item.usage.useCount").doesNotExist())
                .andExpect(jsonPath("$.collection.status").value("PARTIAL"))
                .andExpect(jsonPath("$.collection.recordedPluginUses").value(1));
    }
    @Test void listGroupsCollectionStatusByIntegrationOfPageCoupons() throws Exception {
        Long otherPos=integration(storeId);
        coupon(storeId,otherPos,DAY,DAY,"다른 POS 쿠폰","{}");
        event(couponId,posId,null,"plugin-order:t-2","USE","1000","5000",at(DAY),null);
        call(range(get(base))).andExpect(status().isOk())
                .andExpect(jsonPath("$.collections.length()").value(2))
                .andExpect(jsonPath("$.collections[0].integrationId").value(Math.min(posId,otherPos)))
                .andExpect(jsonPath("$.collections[?(@.integrationId=="+posId+")].status").value(hasItem("PARTIAL")))
                .andExpect(jsonPath("$.collections[?(@.integrationId=="+otherPos+")].status").value(hasItem("NOT_RECEIVED")));
        call(range(get(base)).param("page","5")).andExpect(jsonPath("$.collections").isEmpty());
    }
    @Test void sameExternalEventReplayIsIgnoredByUniqueKey() throws Exception {
        Long order=order(DAY,5000);
        event(couponId,posId,order,"same-event","USE","1000.25","5000.25",at(DAY),null);
        // 수집 쪽이 DB 유일 키로 재전송을 무시하는 상황을 재현한다. 수집 API 구현을 뜻하지 않는다.
        jdbc.update("""
            INSERT INTO coupon_redemption(store_id,integration_id,external_event_id,pos_coupon_code,coupon_id,sales_order_id,event_type,discount_amount,order_amount,occurred_at,received_at)
            VALUES(?,?,?,?,?,?,'USE',1000.25,5000.25,?,now()) ON CONFLICT(integration_id,external_event_id) DO NOTHING
            """,storeId,posId,"same-event",code(couponId),couponId,order,Timestamp.from(at(DAY)));
        detail().andExpect(status().isOk()).andExpect(jsonPath("$.item.usage.recordedUseEvents").value(1))
                .andExpect(jsonPath("$.item.usage.useCount").value(1)).andExpect(jsonPath("$.item.usage.discountAmount").value(1000.25))
                .andExpect(jsonPath("$.item.usage.appliedSales").value(5000.25));
    }
    @Test void differentExternalEventsOnSameOrderAreNotAssumedToBeReplay() throws Exception {
        Long order=order(DAY,5000);
        event(couponId,posId,order,"use-one","USE","1000.25","5000.25",at(DAY),null);
        event(couponId,posId,order,"use-two","USE","1000.25","5000.25",at(DAY),null);
        detail().andExpect(status().isOk()).andExpect(jsonPath("$.item.usage.recordedUseEvents").value(2))
                .andExpect(jsonPath("$.item.usage.status").value("INCONSISTENT"))
                .andExpect(jsonPath("$.item.usage.useCount").doesNotExist())
                .andExpect(jsonPath("$.item.usage.discountAmount").doesNotExist())
                .andExpect(jsonPath("$.item.usage.appliedSales").doesNotExist())
                .andExpect(jsonPath("$.item.usage.missingReasons",hasItem("MULTIPLE_USES_PER_ORDER_UNCONFIRMED")));
        call(range(get(base))).andExpect(jsonPath("$.coupons.content[0].usage.status").value("INCONSISTENT"));
        call(range(get(base+"/"+couponId+"/redemptions"))).andExpect(jsonPath("$.events.totalElements").value(2));
    }
    @Test void lateCancellationChangesOriginalUsePeriodOnly() throws Exception {
        Long order=order(DAY,5000), use=event(couponId,posId,order,"use","USE","1000","5000",at(DAY),null);
        event(couponId,posId,order,"cancel-1","CANCEL","-1000","5000",at(LocalDate.of(2026,11,2)),use);
        event(couponId,posId,order,"cancel-2","CANCEL","-1000","5000",at(LocalDate.of(2026,11,2)),use);
        detail().andExpect(status().isOk()).andExpect(jsonPath("$.item.usage.useCount").value(0))
                .andExpect(jsonPath("$.item.usage.discountAmount").value(0)).andExpect(jsonPath("$.item.usage.appliedSales").value(0));
        call(get(base+"/"+couponId+"/performance").param("from","2026-11-02").param("to","2026-11-02"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.item.usage.status").value("NO_RECORDS"))
                .andExpect(jsonPath("$.item.usage.useCount").doesNotExist());
    }
    @Test void refundUsesRecordedDiscountButKeepsUnknownMetricsNull() throws Exception {
        Long order=order(DAY,5000), use=event(couponId,posId,order,"use","USE","1000","5000",at(DAY),null);
        event(couponId,posId,order,"refund","REFUND","-400","2000",at(DAY.plusDays(1)),use);
        detail().andExpect(status().isOk()).andExpect(jsonPath("$.item.usage.discountAmount").value(600))
                .andExpect(jsonPath("$.item.usage.useCount").doesNotExist()).andExpect(jsonPath("$.item.usage.appliedSales").doesNotExist())
                .andExpect(jsonPath("$.item.usage.missingReasons",hasItem("REFUND_SEMANTICS_UNCONFIRMED")));
    }
    @Test void unmatchedOriginalRequiresReviewInsteadOfNegativeTotals() throws Exception {
        event(couponId,posId,null,"orphan","CANCEL","-1000",null,at(DAY),null);
        detail().andExpect(status().isOk()).andExpect(jsonPath("$.item.usage.status").value("INCONSISTENT"))
                .andExpect(jsonPath("$.item.usage.discountAmount").doesNotExist());
    }
    @Test void wrongStoreAndForeignCouponAreDenied() throws Exception {
        Long owner=member(), other=store(owner), otherCoupon=coupon(other,integration(other),DAY,DAY,"다른 쿠폰","{}");
        call(range(get("/api/stores/"+other+"/coupons"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        call(range(get(base+"/"+otherCoupon+"/performance"))).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("COUPON_NOT_FOUND"));
        call(range(get(base+"/"+otherCoupon+"/redemptions"))).andExpect(status().isNotFound());
        call(range(get(base))).andExpect(jsonPath("$.coupons.totalElements").value(1));
    }
    @Test void invalidDatesStatusPageAndMissingInputsHaveErrorBodies() throws Exception {
        for (MockHttpServletRequestBuilder request:new MockHttpServletRequestBuilder[]{
                get(base).param("from","2026-10-16").param("to","2026-10-15"),get(base).param("from","abc").param("to","2026-10-15"),
                get(base).param("from","2026-01-01").param("to","2027-01-02"),get(base).param("from","2026-10-01"),
                range(get(base)).param("status","INVALID"),range(get(base)).param("page","-1"),range(get(base)).param("size","101"),range(get(base)).param("size","0")}) {
            call(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COUPON_INVALID_REQUEST"))
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }
    }
    @Test void listUsesDeterministicPagesPeriodOverlapAndStateFilter() throws Exception {
        coupon(storeId,posId,DAY,DAY,"2번째 쿠폰","{}");coupon(storeId,posId,DAY.plusYears(2),DAY.plusYears(2),"미래 쿠폰","{}");
        call(range(get(base)).param("size","1")).andExpect(status().isOk()).andExpect(jsonPath("$.coupons.totalElements").value(2))
                .andExpect(jsonPath("$.coupons.content[0].coupon.name").value("2번째 쿠폰"));
        call(range(get(base)).param("size","1").param("page","1")).andExpect(jsonPath("$.coupons.content[0].coupon.name").value("성과 쿠폰"));
        call(range(get(base)).param("status","UPCOMING")).andExpect(jsonPath("$.coupons.totalElements").value(0));
    }
    @Test void eventPagesUseEventDateAndDoNotExposeExternalEventIds() throws Exception {
        Long order=order(DAY,5000), use=event(couponId,posId,order,"private-event-id","USE","1000","5000",at(DAY),null);
        event(couponId,posId,order,"private-refund-id","REFUND","-400","2000",at(DAY.plusDays(1)),use);
        call(range(get(base+"/"+couponId+"/redemptions")).param("size","1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.events.totalElements").value(1)).andExpect(jsonPath("$.events.content[0].eventType").value("USE"))
                .andExpect(jsonPath("$.events.content[0].externalEventId").doesNotExist());
        call(get(base+"/"+couponId+"/redemptions").param("from",DAY.toString()).param("to",DAY.plusDays(1).toString()).param("size","1"))
                .andExpect(jsonPath("$.events.totalElements").value(2)).andExpect(jsonPath("$.events.content[0].eventType").value("REFUND"));
    }
    @Test void koreanMidnightBelongsToCorrectUseDate() throws Exception {
        Long order=order(DAY,5000);
        event(couponId,posId,order,"before-midnight","USE","1000","5000",DAY.atStartOfDay(KST).toInstant().minusMillis(1),null);
        detail().andExpect(jsonPath("$.item.usage.status").value("NO_RECORDS"));
        event(couponId,posId,order,"at-midnight","USE","1000","5000",DAY.atStartOfDay(KST).toInstant(),null);
        detail().andExpect(jsonPath("$.item.usage.useCount").value(1));
    }
    @Test void legacyConditionsDoNotFailEntireList() throws Exception {
        jdbc.update("UPDATE coupon SET conditions='[]'::jsonb WHERE coupon_id=?",couponId);
        call(range(get(base))).andExpect(status().isOk()).andExpect(jsonPath("$.coupons.content[0].conditionsReadable").value(false));
    }
    @Test void maximum366DaysAndEmptyPageAreValid() throws Exception {
        call(get(base).param("from","2026-01-01").param("to","2027-01-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.coupons.totalElements").value(1));
        call(range(get(base)).param("page","5")).andExpect(status().isOk())
                .andExpect(jsonPath("$.coupons.totalElements").value(1)).andExpect(jsonPath("$.coupons.content").isEmpty());
    }
    @Test void salesComparisonUsesExistingSalesServiceAndLabelsObservation() throws Exception {
        order(LocalDate.of(2026,9,30),2000);order(DAY,5000);
        detail().andExpect(status().isOk()).andExpect(jsonPath("$.comparison.comparable").value(true))
                .andExpect(jsonPath("$.comparison.before.calendarDays").value(1)).andExpect(jsonPath("$.comparison.before.orderCount").value(1))
                .andExpect(jsonPath("$.comparison.during.salesAmount").value(5000)).andExpect(jsonPath("$.comparison.salesChange.amount").value(3000))
                .andExpect(jsonPath("$.comparison.before.from").value("2026-09-30"))
                .andExpect(jsonPath("$.comparison.before.to").value("2026-09-30"))
                .andExpect(jsonPath("$.comparison.during.from").value(DAY.toString()))
                .andExpect(jsonPath("$.comparison.limitations",hasItem("OBSERVATION_NOT_CAUSAL")))
                .andExpect(jsonPath("$.comparison.limitations",hasItem("NON_ADJACENT_BASELINE")));
    }
    @Test void runningCouponComparesOnlyCompletedDaysAndLeavesUsageRangeUnchanged() throws Exception {
        LocalDate today=LocalDate.now(KST), start=today.minusDays(3);
        Long running=coupon(storeId,posId,start,today.plusDays(5),"운영 중 쿠폰","{}");
        order(start.minusDays(3),2000);order(start,5000);Long todayOrder=order(today,90000);
        event(running,posId,todayOrder,"today-use","USE","1000","90000",today.atStartOfDay(KST).toInstant(),null);
        jdbc.update("UPDATE integration SET last_synced_at=now() WHERE integration_id=?",posId);
        call(get(base+"/"+running+"/performance").param("from",start.toString()).param("to",today.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.to").value(today.toString()))
                .andExpect(jsonPath("$.item.usage.useCount").value(1))
                .andExpect(jsonPath("$.comparison.comparable").value(true))
                .andExpect(jsonPath("$.comparison.during.from").value(start.toString()))
                .andExpect(jsonPath("$.comparison.during.to").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.comparison.during.calendarDays").value(3))
                .andExpect(jsonPath("$.comparison.during.inProgress").value(false))
                .andExpect(jsonPath("$.comparison.during.salesAmount").value(5000))
                .andExpect(jsonPath("$.comparison.before.from").value(start.minusDays(3).toString()))
                .andExpect(jsonPath("$.comparison.before.to").value(start.minusDays(1).toString()))
                .andExpect(jsonPath("$.comparison.salesChange.amount").value(3000))
                .andExpect(jsonPath("$.comparison.limitations",hasItem("TODAY_AND_FUTURE_EXCLUDED")));
    }
    @Test void missingCompletedDayStillPreventsComparison() throws Exception {
        LocalDate today=LocalDate.now(KST), start=today.minusDays(3);
        Long running=coupon(storeId,posId,start,today.plusDays(5),"일부 미수신 쿠폰","{}");
        order(start.minusDays(3),2000);order(start,5000);
        jdbc.update("UPDATE integration SET last_synced_at=? WHERE integration_id=?",
                Timestamp.from(start.atTime(23,59).atZone(KST).toInstant()),posId);
        call(get(base+"/"+running+"/performance").param("from",start.toString()).param("to",today.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.comparison.comparable").value(false))
                .andExpect(jsonPath("$.comparison.during.to").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.comparison.during.complete").value(false))
                .andExpect(jsonPath("$.comparison.salesChange").doesNotExist())
                .andExpect(jsonPath("$.comparison.limitations",hasItem("SALES_NOT_FULLY_RECEIVED")));
    }
    @Test void couponStartingTodayHasNoCompletedComparisonYet() throws Exception {
        LocalDate today=LocalDate.now(KST);
        Long running=coupon(storeId,posId,today,today.plusDays(5),"오늘 시작 쿠폰","{}");
        call(get(base+"/"+running+"/performance").param("from",today.toString()).param("to",today.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.comparison.comparable").value(false))
                .andExpect(jsonPath("$.comparison.before").doesNotExist())
                .andExpect(jsonPath("$.comparison.during").doesNotExist())
                .andExpect(jsonPath("$.comparison.salesChange").doesNotExist())
                .andExpect(jsonPath("$.comparison.limitations",hasItem("NO_OPERATING_DAYS_IN_RANGE")));
    }
    private ResultActions detail() throws Exception {return call(range(get(base+"/"+couponId+"/performance")));}
    private ResultActions call(MockHttpServletRequestBuilder r) throws Exception {return mvc.perform(r.with(jwt().jwt(j->j.subject(memberId.toString()))));}
    private MockHttpServletRequestBuilder range(MockHttpServletRequestBuilder r) {return r.param("from",DAY.toString()).param("to",DAY.toString());}
    private Long member() {return members.save(Member.create("p"+UUID.randomUUID().toString().substring(0,20),"hash","테스트","01000000000")).getId();}
    private Long store(Long m) {return stores.save(Store.create(m,"%09d1".formatted(m),"성과매장","테스트",LocalDate.of(2020,1,1))).getId();}
    private Long integration(Long s) {return jdbc.queryForObject("INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at,last_synced_at) VALUES(?,'TOSS_PLACE','CONNECTED',?,'test/ref',now(),'2026-11-30T00:00:00Z') RETURNING integration_id",Long.class,s,UUID.randomUUID().toString());}
    private Long coupon(Long s,Long pos,LocalDate from,LocalDate to,String name,String conditions) {
        String key="perf-"+UUID.randomUUID();
        Long suggestion=jdbc.queryForObject("INSERT INTO suggestion(store_id,workflow_key,version,change_source,suggestion_type,urgency_level,priority,title,payload,evidence,status,business_date) VALUES(?,?,1,'AI_GENERATED','COUPON','NORMAL',1,?,'{}','{}','APPROVED',current_date) RETURNING suggestion_id",Long.class,s,key,name);
        Long approval=jdbc.queryForObject("INSERT INTO approval(store_id,suggestion_id,decided_by_member_id,decision,decided_at) VALUES(?,?,?,'APPROVED',now()) RETURNING approval_id",Long.class,s,suggestion,memberId);
        return jdbc.queryForObject("INSERT INTO coupon(store_id,approval_id,integration_id,name,conditions,valid_from,valid_to,issue_qty,usage_limit_qty,pos_sync_status,pos_coupon_code,workflow_key) VALUES(?,?,?,?,?::jsonb,?,?,100,100,'SYNCED',?,?) RETURNING coupon_id",Long.class,s,approval,pos,name,conditions,Date.valueOf(from),Date.valueOf(to),"code-"+key,key);
    }
    private Long order(LocalDate day,int amount) {
        Long id=jdbc.queryForObject("INSERT INTO sales_order(store_id,integration_id,external_order_id,ordered_at,business_date,total_amount,discount_amount,status,received_at,raw_payload) VALUES(?,?,?,?,?,?,0,'COMPLETED',now(),'{}') RETURNING sales_order_id",Long.class,storeId,posId,UUID.randomUUID().toString(),Timestamp.from(at(day)),Date.valueOf(day),amount);
        jdbc.update("INSERT INTO sales_order_item(store_id,sales_order_id,line_no,pos_menu_code,menu_name,quantity,unit_price,amount,deduct_status) VALUES(?,?,1,'test','테스트',1,?,?,'SKIPPED')",storeId,id,amount,amount);return id;
    }
    private Long event(Long coupon,Long pos,Long order,String key,String type,String discount,String amount,Instant occurred,Long original) {
        return jdbc.queryForObject("INSERT INTO coupon_redemption(store_id,integration_id,external_event_id,pos_coupon_code,coupon_id,sales_order_id,event_type,discount_amount,order_amount,occurred_at,received_at,original_coupon_redemption_id) VALUES(?,?,?,?,?,?,?,?,?,?,now(),?) RETURNING coupon_redemption_id",Long.class,storeId,pos,key,code(coupon),coupon,order,type,new BigDecimal(discount),amount==null?null:new BigDecimal(amount),Timestamp.from(occurred),original);
    }
    private String code(Long coupon) {return jdbc.queryForObject("SELECT pos_coupon_code FROM coupon WHERE coupon_id=?",String.class,coupon);}
    private static Instant at(LocalDate day) {return day.atTime(12,0).atZone(KST).toInstant();}
}
