package com.nansogong;

import com.nansogong.dto.*;
import com.nansogong.exception.ExpenseException;
import com.nansogong.model.*;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.ExpenseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;
import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 5-3 HTTP 요청 → 비용/확인/거래 DB → 조회. 모든 데이터는 Testcontainers에만 저장한다. */
@SpringBootTest(properties = {"app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class ExpenseFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @Autowired ExpenseService expenses;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    MockMvc mvc;
    Long memberId, storeId, otherStoreId, accountId;
    String url;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = members.saveAndFlush(Member.create("e" + UUID.randomUUID().toString().substring(0,20), "hash", "테스트", "01000000000")).getId();
        storeId = stores.saveAndFlush(Store.create(memberId, "%09d1".formatted(memberId), "비용카페", "테스트", LocalDate.of(2026,1,1))).getId();
        Long anotherMember = members.saveAndFlush(Member.create("e" + UUID.randomUUID().toString().substring(0,20), "hash", "다른사장", "01000000001")).getId();
        otherStoreId = stores.saveAndFlush(Store.create(anotherMember, "%09d2".formatted(anotherMember), "다른카페", "다른사장", LocalDate.of(2026,1,1))).getId();
        Long integration = jdbc.queryForObject("INSERT INTO integration(store_id,provider,status,auth_ref,connected_at) VALUES (?, 'OPEN_BANKING','CONNECTED','test/ref',now()) RETURNING integration_id", Long.class, storeId);
        accountId = jdbc.queryForObject("""
            INSERT INTO bank_account(store_id,integration_id,institution_name,account_mask,account_ref,alias,is_included,status,connected_at)
            VALUES (?,?,'테스트은행','***1234',?,'테스트',true,'CONNECTED',now()) RETURNING bank_account_id
            """, Long.class, storeId, integration, UUID.randomUUID().toString());
        url = "/api/stores/" + storeId + "/sales/expenses";
    }

    @Test void manualCreateReadUpdateExcludeAndOriginalPeriodContract() throws Exception {
        long id = create(cost("RENT",1500000,"2026-11-01","2026-11-30","EVEN"));
        call(get(url+"/"+id)).andExpect(status().isOk()).andExpect(jsonPath("$.source").value("MANUAL"))
                .andExpect(jsonPath("$.bankDate").value(nullValue()));
        call(get(url).param("from","2026-11-10").param("to","2026-11-19")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.content[0].amount").value(1500000));
        call(put(url+"/"+id).contentType(MediaType.APPLICATION_JSON).content(json(cost("RENT",1600000,"2026-11-01","2026-11-30","EVEN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amount").value(1600000));
        call(get(url+"/period").param("from","2026-11-10").param("to","2026-11-19"))
                .andExpect(jsonPath("$.expenses[0].amount").value(1600000)).andExpect(jsonPath("$.confirmations",hasSize(5)))
                .andExpect(jsonPath("$.unconfirmed",hasSize(5)));
        call(patch(url+"/"+id+"/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"EXCLUDED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXCLUDED"));
        call(get(url+"/period").param("from","2026-11-01").param("to","2026-11-30")).andExpect(jsonPath("$.expenses",hasSize(0)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expense WHERE expense_id=?",Integer.class,id)).isEqualTo(1);
    }

    @Test void creationReplayAndKeyReuseAreDistinctFromDuplicateCandidate() throws Exception {
        var body=cost("FEE",33000,"2026-11-01","2026-11-30","EVEN");
        long id=id(call(post(url).header("Idempotency-Key","same-key").contentType(MediaType.APPLICATION_JSON).content(json(body))).andExpect(status().isCreated()).andReturn());
        call(post(url).header("Idempotency-Key","same-key").contentType(MediaType.APPLICATION_JSON).content(json(body)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.expenseId").value(id));
        body.put("amount",34000);
        call(post(url).header("Idempotency-Key","same-key").contentType(MediaType.APPLICATION_JSON).content(json(body)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EXPENSE_REQUEST_KEY_REUSED"));
        call(post(url).contentType(MediaType.APPLICATION_JSON).content(json(body))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message",not(emptyString())));
        assertThat(count()).isEqualTo(1);
    }

    @Test void listFiltersAndPageBound() throws Exception {
        create(cost("RENT",1,"2026-11-01","2026-11-30","EVEN"));
        create(cost("UTILITY",2,"2026-11-02","2026-11-02","ON_DATE"));
        create(cost("FEE",3,"2026-10-01","2026-10-31","EVEN"));
        call(get(url).param("from","2026-11-01").param("to","2026-11-30").param("category","RENT").param("status","APPLIED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        call(get(url).param("from","2026-11-01").param("to","2026-11-30").param("size","1").param("page","1"))
                .andExpect(jsonPath("$.totalElements").value(2)).andExpect(jsonPath("$.content[0].category").value("RENT"));
    }

    @Test void wrongOwnerAndForeignIdsNeverExposeOrWriteData() throws Exception {
        long id=create(cost("OTHER",100,"2026-11-01","2026-11-01","ON_DATE"));
        String foreign="/api/stores/"+otherStoreId+"/sales/expenses";
        call(get(foreign).param("from","2026-11-01").param("to","2026-11-30")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        call(post(foreign).header("Idempotency-Key","foreign").contentType(MediaType.APPLICATION_JSON).content(json(cost("FEE",1,"2026-11-01","2026-11-01","ON_DATE"))))
                .andExpect(status().isForbidden());
        mvc.perform(get(url+"/"+id)).andExpect(status().isUnauthorized());
        mvc.perform(get(url+"/"+id).with(jwt().jwt(j->j.subject("999999999")))).andExpect(status().isForbidden());
        jdbc.update("UPDATE expense SET store_id=? WHERE expense_id=?", otherStoreId,id);
        call(get(url+"/"+id)).andExpect(status().isNotFound());
        call(put(url+"/"+id).contentType(MediaType.APPLICATION_JSON).content(json(cost("OTHER",5,"2026-11-01","2026-11-01","ON_DATE"))))
                .andExpect(status().isNotFound());
    }

    @ParameterizedTest @ValueSource(strings={"-1","0.001","100000000000000000"})
    void invalidAmountsReturnCodeAndMessage(String amount) throws Exception {
        var body=cost("RENT",1,"2026-11-01","2026-11-30","EVEN");body.put("amount",new BigDecimal(amount));
        call(post(url).header("Idempotency-Key","bad").contentType(MediaType.APPLICATION_JSON).content(json(body)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EXPENSE_INVALID_REQUEST"));
        assertThat(count()).isZero();
    }

    @Test void invalidPeriodEnumAndDateQueriesAreActionable() throws Exception {
        for (var body:List.of(cost("RENT",1,"2026-12-01","2026-11-30","EVEN"),cost("RENT",1,"2026-11-01","2026-11-30","ON_DATE"),cost("SUPPLIER_PAYMENT",1,"2026-11-01","2026-11-01","ON_DATE"))) {
            call(post(url).header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(json(body)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message",not(emptyString())));
        }
        call(get(url).param("from","wrong").param("to","2026-11-30")).andExpect(status().isBadRequest());
        call(get(url).param("from","2026-11-01")).andExpect(status().isBadRequest());
        call(get(url).param("from","2025-01-01").param("to","2026-11-30")).andExpect(status().isBadRequest());
    }

    @Test void bankCreationUsesKoreanDayAndFixedBankAmountAndIsIdempotent() throws Exception {
        long bank=bank("2026-11-30T16:00:00Z",12345,"NEEDS_CHECK","OUT");
        var request=post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","bank-create").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"UTILITY\"}");
        long id=id(call(request).andExpect(status().isCreated()).andExpect(jsonPath("$.periodStart").value("2026-12-01"))
                .andExpect(jsonPath("$.periodEnd").value("2026-12-01")).andExpect(jsonPath("$.bankDate").value("2026-12-01"))
                .andExpect(jsonPath("$.source").value("BANK")).andExpect(jsonPath("$.amount").value(12345)).andReturn());
        call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","bank-create").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"UTILITY\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.expenseId").value(id));
        call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","another-key").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"UTILITY\"}"))
                .andExpect(status().isConflict());
        call(get(url+"/bank-transactions").param("from","2026-12-01").param("to","2026-12-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].linkedExpenseId").value(id))
                .andExpect(jsonPath("$.content[0].categorySource").value("OWNER"));
    }

    @ParameterizedTest @CsvSource({"ON_DATE,2026-11-12,true","ON_DATE,2026-11-13,false","ON_DATE,2026-11-06,true","ON_DATE,2026-11-05,false",
            "EVEN,2026-10-25,true","EVEN,2026-10-24,false","EVEN,2026-12-07,true","EVEN,2026-12-08,false"})
    void duplicateDateBoundaries(String allocation,String date,boolean duplicate) throws Exception {
        create(cost("RENT",100000,"2026-11-"+(allocation.equals("ON_DATE")?"09":"01"),allocation.equals("ON_DATE")?"2026-11-09":"2026-11-30",allocation));
        long bank=bank(date+"T10:00:00+09:00",100000,"RENT","OUT");
        call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","boundary").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"RENT\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value(duplicate?"DUPLICATE_CANDIDATE":"APPLIED"));
    }

    @Test void sameCostResolutionMovesLinkAndPreservesSourceAndOnlyOneAppliedCost() throws Exception {
        long original=create(cost("RENT",100000,"2026-11-01","2026-11-30","EVEN"));
        long bank=bank("2026-11-05T10:00:00+09:00",100000,"RENT","OUT");
        long candidate=id(call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","candidate").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"RENT\"}"))
                .andExpect(jsonPath("$.status").value("DUPLICATE_CANDIDATE")).andReturn());
        call(get(url+"/"+candidate+"/duplicate-candidates")).andExpect(jsonPath("$.content[0].expenseId").value(original));
        String decision=json(Map.of("decision","SAME","targetExpenseId",original));
        for(int i=0;i<2;i++) call(post(url+"/"+candidate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content(decision))
                .andExpect(status().isOk()).andExpect(jsonPath("$.expenseId").value(original))
                .andExpect(jsonPath("$.source").value("MANUAL")).andExpect(jsonPath("$.bankTransactionId").value(bank));
        call(get(url+"/"+candidate)).andExpect(jsonPath("$.status").value("EXCLUDED")).andExpect(jsonPath("$.duplicateOfExpenseId").value(original));
        call(patch(url+"/"+candidate+"/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPLIED\"}"))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expense WHERE store_id=? AND status='APPLIED'",Integer.class,storeId)).isEqualTo(1);
    }

    @Test void separateCostDecisionAndTargetMismatch() throws Exception {
        create(cost("FEE",100,"2026-11-01","2026-11-01","ON_DATE"));
        long candidate=create(cost("FEE",100,"2026-11-01","2026-11-01","ON_DATE"));
        long another=create(cost("UTILITY",500,"2026-11-01","2026-11-01","ON_DATE"));
        call(post(url+"/"+candidate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content(json(Map.of("decision","SAME","targetExpenseId",another))))
                .andExpect(status().isConflict());
        call(post(url+"/"+candidate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"SEPARATE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPLIED"));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void memoEditPreservesBothOriginalAndSeparateBankCost(boolean editOriginal) throws Exception {
        long original=create(cost("RENT",100000,"2026-11-01","2026-11-30","EVEN"));
        long bank=bank("2026-11-05T10:00:00+09:00",100000,"RENT","OUT");
        long separate=id(call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","separate-memo")
                .contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"RENT\"}"))
                .andExpect(jsonPath("$.status").value("DUPLICATE_CANDIDATE")).andReturn());
        call(post(url+"/"+separate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"SEPARATE\"}"))
                .andExpect(jsonPath("$.status").value("APPLIED"));
        var changed=editOriginal ? cost("RENT",100000,"2026-11-01","2026-11-30","EVEN")
                : cost("RENT",100000,"2026-11-05","2026-11-05","ON_DATE");
        changed.put("memo","메모만 수정");
        call(put(url+"/"+(editOriginal?original:separate)).contentType(MediaType.APPLICATION_JSON).content(json(changed)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPLIED"));
        call(get(url+"/period").param("from","2026-11-01").param("to","2026-11-30"))
                .andExpect(jsonPath("$.expenses[*].expenseId",containsInAnyOrder((int)original,(int)separate)));
    }

    @Test void bankLinkPreservesOriginalAndExplicitSeparateDecision() throws Exception {
        long original=create(cost("RENT",100000,"2026-11-01","2026-11-30","EVEN"));
        long separate=create(cost("RENT",100000,"2026-11-01","2026-11-30","EVEN"));
        call(post(url+"/"+separate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"SEPARATE\"}"))
                .andExpect(jsonPath("$.status").value("APPLIED"));
        for(long expense:List.of(original,separate)) {
            long bank=bank("2026-11-05T10:00:00+09:00",100000,"RENT","OUT");
            call(put(url+"/"+expense+"/bank-transaction").contentType(MediaType.APPLICATION_JSON).content(json(Map.of("bankTransactionId",bank))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPLIED"));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expense WHERE store_id=? AND status='APPLIED'",Integer.class,storeId)).isEqualTo(2);
    }

    @Test void categoryConfirmationPreservesDecisionButChangedCategoryRechecksDuplicates() throws Exception {
        create(cost("RENT",100000,"2026-11-01","2026-11-30","EVEN"));
        create(cost("UTILITY",100000,"2026-11-01","2026-11-30","EVEN"));
        long bank=bank("2026-11-05T10:00:00+09:00",100000,"RENT","OUT");
        long separate=id(call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","separate-category")
                .contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"RENT\"}")).andReturn());
        call(post(url+"/"+separate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"SEPARATE\"}"))
                .andExpect(jsonPath("$.status").value("APPLIED"));
        jdbc.update("UPDATE bank_transaction SET category_source='AUTO' WHERE bank_transaction_id=?",bank);
        call(patch(url+"/bank-transactions/"+bank+"/category").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"RENT\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.categorySource").value("OWNER"));
        call(get(url+"/"+separate)).andExpect(jsonPath("$.status").value("APPLIED"));
        call(patch(url+"/bank-transactions/"+bank+"/category").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"UTILITY\"}"))
                .andExpect(status().isOk());
        call(get(url+"/"+separate)).andExpect(jsonPath("$.status").value("DUPLICATE_CANDIDATE"));
    }

    @Test void restoringExcludedCostRequiresDuplicateConfirmationAgain() throws Exception {
        create(cost("RENT",100000,"2026-11-01","2026-11-30","EVEN"));
        long separate=create(cost("RENT",100000,"2026-11-01","2026-11-30","EVEN"));
        call(post(url+"/"+separate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"SEPARATE\"}"))
                .andExpect(jsonPath("$.status").value("APPLIED"));
        call(patch(url+"/"+separate+"/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"EXCLUDED\"}"))
                .andExpect(jsonPath("$.status").value("EXCLUDED"));
        for(int i=0;i<2;i++) call(patch(url+"/"+separate+"/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPLIED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DUPLICATE_CANDIDATE"));
        call(get(url+"/period").param("from","2026-11-01").param("to","2026-11-30"))
                .andExpect(jsonPath("$.expenses",hasSize(1)));
        call(post(url+"/"+separate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"SEPARATE\"}"))
                .andExpect(jsonPath("$.status").value("APPLIED"));
    }

    @ParameterizedTest @ValueSource(strings={"amount","category","periodStart","periodEnd","allocation"})
    void editingDuplicateCriteriaRequiresConfirmationAgain(String field) throws Exception {
        String end=field.equals("allocation")?"2026-11-01":"2026-11-30";
        var body=cost("RENT",100000,"2026-11-01",end,"EVEN");
        create(body);
        long separate=create(body);
        call(post(url+"/"+separate+"/duplicate-resolutions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"SEPARATE\"}"))
                .andExpect(jsonPath("$.status").value("APPLIED"));
        body.put(field,switch(field) {
            case "amount" -> 200000;
            case "category" -> "UTILITY";
            case "periodStart" -> "2026-11-02";
            case "periodEnd" -> "2026-11-29";
            case "allocation" -> "ON_DATE";
            default -> throw new IllegalArgumentException(field);
        });
        create(body);
        call(put(url+"/"+separate).contentType(MediaType.APPLICATION_JSON).content(json(body)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DUPLICATE_CANDIDATE"));
    }

    @Test void incomingSupplierAndForeignTransactionsCannotBecomeOperatingCosts() throws Exception {
        for(long bank:List.of(bank("2026-11-01T10:00:00+09:00",100,"OTHER","IN"),bank("2026-11-01T10:00:00+09:00",100,"SUPPLIER_PAYMENT","OUT"))) {
            call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","bad-bank-"+bank).contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"OTHER\"}"))
                    .andExpect(status().isBadRequest());
        }
        long foreign=bank("2026-11-01T10:00:00+09:00",100,"FEE","OUT");
        jdbc.update("UPDATE bank_transaction SET store_id=? WHERE bank_transaction_id=?",otherStoreId,foreign);
        call(post(url+"/bank-transactions/"+foreign+"/expenses").header("Idempotency-Key","foreign").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"FEE\"}"))
                .andExpect(status().isNotFound());
        assertThat(count()).isZero();
    }

    @Test void linkedAmountMustMatchAndClassificationUpdatesCostAndInvalidatesChecks() throws Exception {
        long id=create(cost("RENT",100,"2026-11-01","2026-11-30","EVEN"));
        long bank=bank("2026-11-01T10:00:00+09:00",100,"NEEDS_CHECK","OUT");
        for(int i=0;i<2;i++)call(put(url+"/"+id+"/bank-transaction").contentType(MediaType.APPLICATION_JSON).content(json(Map.of("bankTransactionId",bank))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.source").value("MANUAL"));
        check("RENT","CONFIRMED");check("UTILITY","NOT_APPLICABLE");
        call(patch(url+"/bank-transactions/"+bank+"/category").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"UTILITY\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.categorySource").value("OWNER"));
        call(get(url+"/"+id)).andExpect(jsonPath("$.category").value("UTILITY"));
        assertThat(confirmationCount()).isZero();
        call(put(url+"/"+id).contentType(MediaType.APPLICATION_JSON).content(json(cost("UTILITY",101,"2026-11-01","2026-11-30","EVEN"))))
                .andExpect(status().isBadRequest());
        call(patch(url+"/bank-transactions/"+bank+"/category").contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"SUPPLIER_PAYMENT\"}"))
                .andExpect(status().isOk());
        call(get(url+"/"+id)).andExpect(jsonPath("$.status").value("EXCLUDED"));
        call(patch(url+"/"+id+"/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPLIED\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test void missingZeroAndNotApplicableAreSeparateAndNextMonthStartsUnconfirmed() throws Exception {
        call(get(url+"/confirmations").param("year","2026").param("month","11")).andExpect(jsonPath("$.confirmations",hasSize(5)))
                .andExpect(jsonPath("$.confirmations[*].status",everyItem(is("UNCONFIRMED"))));
        create(cost("OTHER",0,"2026-11-01","2026-11-01","ON_DATE"));
        check("OTHER","NOT_APPLICABLE");
        assertThat(confirmationCount()).isEqualTo(1);
        call(get(url+"/confirmations").param("year","2026").param("month","12"))
                .andExpect(jsonPath("$.confirmations[*].status",everyItem(is("UNCONFIRMED"))));
        create(cost("RENT",100,"2026-11-01","2026-11-30","EVEN"));
        call(put(url+"/confirmations/2026/11/RENT").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"NOT_APPLICABLE\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EXPENSE_POSITIVE_COST_EXISTS"));
    }

    @Test void editsResetBothOldAndNewMonthsAndCategories() throws Exception {
        long id=create(cost("FEE",100,"2026-11-15","2026-12-15","EVEN"));
        expenses.confirmMonth(memberId,storeId,2026,11,ExpenseCategory.FEE,new ExpenseConfirmationRequest(ExpenseConfirmationStatus.CONFIRMED));
        expenses.confirmMonth(memberId,storeId,2026,12,ExpenseCategory.FEE,new ExpenseConfirmationRequest(ExpenseConfirmationStatus.CONFIRMED));
        expenses.confirmMonth(memberId,storeId,2027,1,ExpenseCategory.UTILITY,new ExpenseConfirmationRequest(ExpenseConfirmationStatus.NOT_APPLICABLE));
        call(put(url+"/"+id).contentType(MediaType.APPLICATION_JSON).content(json(cost("UTILITY",100,"2027-01-01","2027-01-31","EVEN"))))
                .andExpect(status().isOk());
        assertThat(confirmationCount()).isZero();
    }

    @Test void payrollReplacementValidatesTotalAndRetriesWithoutDuplicates() throws Exception {
        long original=create(cost("PAYROLL",5000,"2026-11-01","2026-11-30","EVEN"));
        long a=bank("2026-11-10T10:00:00+09:00",2000,"NEEDS_CHECK","OUT");
        long b=bank("2026-11-10T11:00:00+09:00",3000,"NEEDS_CHECK","OUT");
        long wrong=bank("2026-11-10T12:00:00+09:00",1000,"PAYROLL","OUT");
        call(put(url+"/"+original+"/payroll-replacements").contentType(MediaType.APPLICATION_JSON).content(parts(a,wrong)))
                .andExpect(status().isBadRequest());
        assertThat(count()).isEqualTo(1);
        for(int i=0;i<2;i++)call(put(url+"/"+original+"/payroll-replacements").contentType(MediaType.APPLICATION_JSON).content(parts(a,b)))
                .andExpect(status().isOk()).andExpect(jsonPath("$",hasSize(2))).andExpect(jsonPath("$[*].allocation",everyItem(is("EVEN"))))
                .andExpect(jsonPath("$[*].replacesExpenseId",everyItem(is((int)original))));
        assertThat(count()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT sum(amount) FROM expense WHERE store_id=? AND status='APPLIED'",BigDecimal.class,storeId)).isEqualByComparingTo("5000");
        call(put(url+"/"+original+"/payroll-replacements").contentType(MediaType.APPLICATION_JSON).content(parts(a,a))).andExpect(status().isBadRequest());
        call(put(url+"/"+original).contentType(MediaType.APPLICATION_JSON).content(json(cost("PAYROLL",1,"2026-11-01","2026-11-30","EVEN"))))
                .andExpect(status().isConflict());
    }

    @Test void payrollDatabaseFailureRollsBackInsertedCostsAndBankClassification() throws Exception {
        long original=create(cost("PAYROLL",5000,"2026-11-01","2026-11-30","EVEN"));
        long a=bank("2026-11-10T10:00:00+09:00",2000,"NEEDS_CHECK","OUT");
        long b=bank("2026-11-10T11:00:00+09:00",3000,"NEEDS_CHECK","OUT");
        jdbc.execute("CREATE FUNCTION expense_test_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.store_id="+storeId+" AND NEW.replaces_expense_id IS NOT NULL AND NEW.amount=3000 THEN RAISE EXCEPTION 'test failure' USING ERRCODE='23514'; END IF; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER expense_test_failure BEFORE INSERT ON expense FOR EACH ROW EXECUTE FUNCTION expense_test_failure()");
        try {
            call(put(url+"/"+original+"/payroll-replacements").contentType(MediaType.APPLICATION_JSON).content(parts(a,b))).andExpect(status().isConflict());
            assertThat(count()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT status FROM expense WHERE expense_id=?",String.class,original)).isEqualTo("APPLIED");
            assertThat(jdbc.queryForList("SELECT category FROM bank_transaction WHERE bank_transaction_id IN (?,?)",String.class,a,b)).containsOnly("NEEDS_CHECK");
        } finally {
            jdbc.execute("DROP TRIGGER expense_test_failure ON expense");jdbc.execute("DROP FUNCTION expense_test_failure()");
        }
    }

    @Test void simultaneousSameKeyCreatesOnce() throws Exception {
        var input=new ExpenseCreateRequest(ExpenseCategory.FEE,new BigDecimal("100"),LocalDate.of(2026,11,1),LocalDate.of(2026,11,30),ExpenseAllocation.EVEN,null);
        try(var pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            Callable<ExpenseWriteResult> work=()->{start.await();return expenses.create(memberId,storeId,"parallel",input);};
            var a=pool.submit(work);var b=pool.submit(work);start.countDown();
            var first=a.get(20,TimeUnit.SECONDS);var second=b.get(20,TimeUnit.SECONDS);
            assertThat(first.expense().expenseId()).isEqualTo(second.expense().expenseId());
            assertThat(first.created()).isNotEqualTo(second.created());
        }
        assertThat(count()).isEqualTo(1);
    }

    @Test void confirmationAndCreationRaceCannotLeavePositiveCostAsNotApplicable() throws Exception {
        var input=new ExpenseCreateRequest(ExpenseCategory.RENT,new BigDecimal("100"),LocalDate.of(2026,11,1),LocalDate.of(2026,11,30),ExpenseAllocation.EVEN,null);
        try(var pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            var create=pool.submit(()->{start.await();return expenses.create(memberId,storeId,"race",input);});
            var confirm=pool.submit(()->{start.await();try{return expenses.confirmMonth(memberId,storeId,2026,11,ExpenseCategory.RENT,new ExpenseConfirmationRequest(ExpenseConfirmationStatus.NOT_APPLICABLE)).status().name();}catch(ExpenseException exception){return exception.getCode();}});
            start.countDown();create.get(20,TimeUnit.SECONDS);confirm.get(20,TimeUnit.SECONDS);
        }
        assertThat(count()).isEqualTo(1);
        assertThat(expenses.confirmations(memberId,storeId,2026,11).stream().filter(c->c.category()==ExpenseCategory.RENT).findFirst().orElseThrow().status())
                .isEqualTo(ExpenseConfirmationStatus.UNCONFIRMED);
    }

    @Test void simultaneousBankCostRegistrationKeepsOneLinkedRow() throws Exception {
        long bank=bank("2026-11-01T10:00:00+09:00",100,"OTHER","OUT");
        var input=new ExpenseBankCreateRequest(ExpenseCategory.OTHER,null,null,null,null);
        try(var pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            Callable<ExpenseWriteResult> work=()->{start.await();return expenses.createFromBank(memberId,storeId,bank,"parallel-bank",input);};
            var a=pool.submit(work);var b=pool.submit(work);start.countDown();
            assertThat(a.get(20,TimeUnit.SECONDS).expense().expenseId()).isEqualTo(b.get(20,TimeUnit.SECONDS).expense().expenseId());
        }
        assertThat(count()).isEqualTo(1);
    }

    @Test void excludedAccountKeepsHistoricalLinkedCostEditableButCannotAddNewCosts() throws Exception {
        long bank=bank("2026-11-01T10:00:00+09:00",100,"OTHER","OUT");
        long id=id(call(post(url+"/bank-transactions/"+bank+"/expenses").header("Idempotency-Key","historical")
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("category","OTHER"))))
                .andExpect(status().isCreated()).andReturn());
        jdbc.update("UPDATE bank_account SET is_included=false WHERE bank_account_id=?",accountId);
        call(put(url+"/"+id).contentType(MediaType.APPLICATION_JSON).content(json(cost("OTHER",100,"2026-11-01","2026-11-30","EVEN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.bankDate").value("2026-11-01"));
        long unlinked=bank("2026-11-02T10:00:00+09:00",200,"OTHER","OUT");
        call(post(url+"/bank-transactions/"+unlinked+"/expenses").header("Idempotency-Key","excluded-account")
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("category","OTHER")))).andExpect(status().isNotFound());
        call(get(url+"/bank-transactions").param("from","2026-11-01").param("to","2026-11-30"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test void separateConcurrentRequestsCannotClaimOneBankTransactionTwice() throws Exception {
        long bank=bank("2026-11-01T10:00:00+09:00",100,"OTHER","OUT");
        var input=new ExpenseBankCreateRequest(ExpenseCategory.OTHER,null,null,null,null);
        try(var pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            java.util.function.Function<String,Callable<String>> work=key->()->{start.await();try {
                expenses.createFromBank(memberId,storeId,bank,key,input);return "CREATED";
            } catch(ExpenseException exception) { return exception.getCode(); }};
            var a=pool.submit(work.apply("first-request"));var b=pool.submit(work.apply("second-request"));start.countDown();
            assertThat(List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("CREATED","EXPENSE_BANK_ALREADY_LINKED");
        }
        assertThat(count()).isEqualTo(1);
    }

    @Test void demoConfirmationScriptsRepeatSafelyAndPreserveOtherStores() throws Exception {
        String fill=java.nio.file.Files.readString(java.nio.file.Path.of("../infra/demo-data/75_expense_confirmation.sql"));
        String reset=java.nio.file.Files.readString(java.nio.file.Path.of("../infra/demo-data/00_expense_confirmation_reset.sql"));
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(tx->{
            Map<String,Long> demoStores=new HashMap<>();
            for(String login:List.of("demo-office","demo-campus","demo-home")) {
                Member owner=members.findByLoginId(login).orElseGet(()->members.saveAndFlush(Member.create(login,"hash","데모","01000000000")));
                Store shop=stores.saveAndFlush(Store.create(owner.getId(),"%09d8".formatted(owner.getId()),"데모","데모",LocalDate.of(2026,1,1)));
                demoStores.put(login,shop.getId());
            }
            LocalDate month=LocalDate.now(ZoneId.of("Asia/Seoul")).withDayOfMonth(1);
            jdbc.update("INSERT INTO expense(store_id,category,amount,period_start,period_end,source,allocation,status) VALUES (?,'RENT',100,?,?,'MANUAL','EVEN','APPLIED')",
                    demoStores.get("demo-office"),month,month.plusMonths(1).minusDays(1));
            expenses.confirmMonth(memberId,storeId,2026,11,ExpenseCategory.FEE,new ExpenseConfirmationRequest(ExpenseConfirmationStatus.CONFIRMED));
            jdbc.execute(fill);jdbc.execute(fill);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM expense_confirmation WHERE store_id=?",Integer.class,demoStores.get("demo-office"))).isEqualTo(5);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM expense_confirmation WHERE store_id=?",Integer.class,demoStores.get("demo-campus"))).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM expense_confirmation WHERE store_id=?",Integer.class,demoStores.get("demo-home"))).isZero();
            jdbc.execute(reset);jdbc.execute(reset);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM expense_confirmation WHERE store_id IN (?,?,?)",Integer.class,demoStores.get("demo-office"),demoStores.get("demo-campus"),demoStores.get("demo-home"))).isZero();
            assertThat(confirmationCount()).isEqualTo(1);
            tx.setRollbackOnly();
        });
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception { return mvc.perform(request.with(jwt().jwt(j->j.subject(memberId.toString())))); }
    private Map<String,Object> cost(String category,Number amount,String from,String to,String allocation) {
        var body=new LinkedHashMap<String,Object>();body.put("category",category);body.put("amount",amount);body.put("periodStart",from);body.put("periodEnd",to);body.put("allocation",allocation);return body;
    }
    private String json(Object value) { return JSON.writeValueAsString(value); }
    private long id(MvcResult result) throws Exception { return JSON.readTree(result.getResponse().getContentAsString()).path("expenseId").asLong(); }
    private long create(Map<String,Object> value) throws Exception { return id(call(post(url).header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(json(value))).andExpect(status().isCreated()).andReturn()); }
    private void check(String category,String state) throws Exception {
        call(put(url+"/confirmations/2026/11/"+category).contentType(MediaType.APPLICATION_JSON).content(json(Map.of("status",state)))).andExpect(status().isOk());
    }
    private int count() { return jdbc.queryForObject("SELECT count(*) FROM expense WHERE store_id=?",Integer.class,storeId); }
    private int confirmationCount() { return jdbc.queryForObject("SELECT count(*) FROM expense_confirmation WHERE store_id=?",Integer.class,storeId); }
    private long bank(String at,int amount,String category,String direction) {
        return jdbc.queryForObject("""
            INSERT INTO bank_transaction(store_id,bank_account_id,external_txn_id,txn_at,txn_time_precision,direction,amount,category,received_at)
            VALUES (?,?,?,?,'TIME',?,?,?,now()) RETURNING bank_transaction_id
            """,Long.class,storeId,accountId,UUID.randomUUID().toString(),OffsetDateTime.parse(at),direction,amount,category);
    }
    private String parts(long... ids) { return json(Map.of("parts",Arrays.stream(ids).mapToObj(id->Map.of("bankTransactionId",id)).toList())); }
}
