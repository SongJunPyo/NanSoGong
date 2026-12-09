package com.nansogong.service;

import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseAlternativeReason;
import com.nansogong.model.PurchaseDesignatedOutcome;
import com.nansogong.model.PurchaseLookupStatus;
import com.nansogong.model.PurchasePlanIssueCode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 발주 계획 검사 · 계산 (#305 · #463 품목 단위). DB 없이 맥락 · 조회 기록 · 이력 단가만으로 판단한다.
 * 우유(ML): 필요 84,000ml · 주 거래처 3 · 지정 상품 P-1002(1L × 10개 = 10,000ml, 26,000원) · 1ml 당 최대 3원 · 상승 10% 까지 · 대체는 1L · 냉장.
 * 제휴몰: mall-b(거래처로 등록 안 함) · mall-c(거래처 9 로 등록함)
 */
class PurchasePlanValidatorTest {

    static final long SUPPLIER = 3L;
    static final long MALL_C_SUPPLIER = 9L;
    static final long MILK = 22L;
    static final String MAIN = PurchaseProductLookupService.shopKey(SUPPLIER, null);
    static final String MALL_B = PurchaseProductLookupService.shopKey(null, "mall-b");
    static final String MALL_C = PurchaseProductLookupService.shopKey(null, "mall-c");   // 제휴몰은 등록해도 mallKey 로 기록한다
    static final OffsetDateTime CHECKED = OffsetDateTime.of(2026, 12, 2, 10, 0, 2, 0, ZoneOffset.ofHours(9));
    static final LocalDate ARRIVAL = LocalDate.of(2026, 12, 3);
    static final PurchasePlanRequest.Alternative OUT_OF_STOCK = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.OUT_OF_STOCK, "P-1002");

    final Map<String, PurchaseProductCheck> checks = new HashMap<>();   // "쇼핑몰|상품" → 조회 결과
    final Map<Long, BigDecimal> lastPrices = new HashMap<>();
    final List<PurchaseContextResponse.PartnerMall> malls = List.of(
            new PurchaseContextResponse.PartnerMall("mall-b", "○○컬리", null),
            new PurchaseContextResponse.PartnerMall("mall-c", "△△몰", MALL_C_SUPPLIER));
    InventoryPurchaseConfig config = new InventoryPurchaseConfig("P-1002", null, "OPT-DEFAULT", null, new BigDecimal("3"),
            new BigDecimal("0.1"), new InventoryPurchaseConfig.Substitutes(null, List.of("1L"),
            List.of(InventoryPurchaseConfig.StorageType.REFRIGERATED)));
    BigDecimal needQty = new BigDecimal("84000");
    LocalDate neededBy = null;

    // ---- 도우미 ----

    static PurchaseLookupResponse.Product product(String id, String name, long packQty, String packUnit, long price, long shipping,
                                                  boolean inStock, List<PurchaseLookupResponse.Option> options) {
        return new PurchaseLookupResponse.Product(id, name, "가나다 유업", options, packQty, packUnit, price, shipping,
                inStock ? ARRIVAL : null, inStock);
    }

    static List<PurchaseLookupResponse.Option> opt(String id) {
        return List.of(new PurchaseLookupResponse.Option(id, "기본"));
    }

    void looked(PurchaseLookupResponse.Product product) {
        lookedAt(MAIN, product);
    }

    void lookedAt(String shop, PurchaseLookupResponse.Product product) {
        checks.put(shop + "|" + product.productId(), new PurchaseProductCheck(PurchaseLookupStatus.SUCCEEDED, null, CHECKED, product));
    }

    void designatedMilk() {
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, true, opt("OPT-DEFAULT")));
    }

    void designatedSoldOut() {
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, false, opt("OPT-DEFAULT")));
    }

    static PurchasePlanRequest.Candidate at(Long supplierId, String mallKey, String ref, String name, String option, int qty,
                                            String unitsPerOrder, long price, long shipping, PurchasePlanRequest.Alternative alternative) {
        return new PurchasePlanRequest.Candidate(supplierId, mallKey, ref, name, option, "가나다 유업", qty, new BigDecimal(unitsPerOrder),
                BigDecimal.valueOf(price), BigDecimal.valueOf(shipping), ARRIVAL, CHECKED, alternative);
    }

    /** 주 거래처 후보 */
    static PurchasePlanRequest.Candidate line(String ref, String name, String option, int qty, String unitsPerOrder, long price,
                                              long shipping, PurchasePlanRequest.Alternative alternative) {
        return at(SUPPLIER, null, ref, name, option, qty, unitsPerOrder, price, shipping, alternative);
    }

    static PurchasePlanRequest.Candidate milkLine(int qty) {
        return line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", qty, "10000", 26000, 0, null);
    }

    /** 지정 상품 OK 계획 */
    PurchaseValidateResponse validate(PurchasePlanRequest.Candidate... candidates) {
        return validate(PurchaseDesignatedOutcome.OK, "P-1002", candidates);
    }

    PurchaseValidateResponse validate(PurchaseDesignatedOutcome outcome, String designatedRef, PurchasePlanRequest.Candidate... candidates) {
        return validate(MILK, SUPPLIER, outcome, designatedRef, candidates);
    }

    boolean alternatives = false;   // 단골 가게 "대안 탐색" 작업 (#423)

    PurchaseValidateResponse validate(long itemId, long designatedSupplier, PurchaseDesignatedOutcome outcome, String designatedRef,
                                      PurchasePlanRequest.Candidate... candidates) {
        var inputs = new PurchasePlanValidator.Inputs(SUPPLIER, item(), malls, lastPrices, (shop, productId) -> checks.get(shop + "|" + productId),
                alternatives);
        return PurchasePlanValidator.validate(inputs, new PurchasePlanRequest(itemId,
                new PurchasePlanRequest.Designated(designatedSupplier, designatedRef, outcome), List.of(candidates)));
    }

    PurchaseContextResponse.Item item() {
        return new PurchaseContextResponse.Item(MILK, "우유", ItemUnit.ML, "팩", new BigDecimal("1000"), new BigDecimal("20000"),
                new BigDecimal("12000"), new BigDecimal("116000"), needQty, needQty == null ? null : needQty.divide(new BigDecimal("1000")),
                List.of(), neededBy, config);
    }

    /** 계획 전체의 문제 코드 */
    static List<PurchasePlanIssueCode> planCodes(PurchaseValidateResponse r) {
        return r.issues().stream().map(PurchaseValidateResponse.Issue::code).toList();
    }

    /** 후보 i 의 문제 코드 */
    static List<PurchasePlanIssueCode> codes(PurchaseValidateResponse r, int i) {
        return r.candidates().get(i).issues().stream().map(PurchaseValidateResponse.Issue::code).toList();
    }

    static List<PurchasePlanIssueCode> codes(PurchaseValidateResponse r) {
        return codes(r, 0);
    }

    // ---- 통과 · 계산 ----

    @Test
    void 지정_상품을_필요량만큼_사면_통과하고_금액은_서버가_계산한다() {
        designatedMilk();
        PurchaseValidateResponse r = validate(milkLine(9));   // ⌈84,000 ÷ 10,000⌉ = 9

        assertThat(r.valid()).isTrue();
        assertThat(r.issues()).isEmpty();
        assertThat(r.candidates()).hasSize(1);
        PurchaseValidateResponse.Calculated calc = r.candidates().get(0).calculated();
        assertThat(calc.lineAmount()).isEqualByComparingTo("234000");
        assertThat(calc.pricePerUnit()).isEqualByComparingTo("2.6");
        assertThat(calc.pricePerUnit().toPlainString()).isEqualTo("2.6");   // 끝 0 · 지수 표기 없음
        assertThat(calc.totalAmount()).isEqualByComparingTo("234000");
    }

    @Test
    void 후보_총액은_줄_금액_더하기_배송비() {
        config = null;
        looked(product("A-200", "우유 1L", 1000, "ml", 2600, 3000, true, List.of()));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT, null);
        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.NO_DESIGNATED_PRODUCT, null,
                line("A-200", "우유 1L", null, 84, "1000", 2600, 3000, alt));
        assertThat(r.valid()).isTrue();
        assertThat(r.candidates().get(0).calculated().totalAmount()).isEqualByComparingTo("221400");   // 84 × 2,600 + 3,000
    }

    @Test
    void 포장_단위를_품목_관리_단위로_바꾼다() {
        assertThat(PurchasePlanValidator.unitsPerPack(ItemUnit.G, 1L, "kg")).contains(new BigDecimal("1000"));
        assertThat(PurchasePlanValidator.unitsPerPack(ItemUnit.G, 1000L, "g")).contains(new BigDecimal("1000"));
        assertThat(PurchasePlanValidator.unitsPerPack(ItemUnit.ML, 2L, " L ")).contains(new BigDecimal("2000"));
        assertThat(PurchasePlanValidator.unitsPerPack(ItemUnit.EA, 30L, "개")).contains(new BigDecimal("30"));
        assertThat(PurchasePlanValidator.unitsPerPack(ItemUnit.ML, 1000L, "g")).isEmpty();   // 단위가 품목과 다름
        assertThat(PurchasePlanValidator.unitsPerPack(ItemUnit.ML, 1L, "병")).isEmpty();
        assertThat(PurchasePlanValidator.unitsPerPack(ItemUnit.ML, 0L, "ml")).isEmpty();
    }

    @Test
    void 관리_단위당_가격은_소수_넷째_자리_반올림() {
        assertThat(PurchasePlanValidator.perUnit(new BigDecimal("1000"), new BigDecimal("3"))).isEqualByComparingTo("333.3333");
        assertThat(PurchasePlanValidator.perUnit(new BigDecimal("2"), new BigDecimal("3"))).isEqualByComparingTo("0.6667");
        assertThat(PurchasePlanValidator.plain(new BigDecimal("100.0000")).toString()).isEqualTo("100");
    }

    // ---- 수량 · 필요량 ----

    @Test
    void 수량은_필요량을_상품_1개_양으로_나눠_올림한_값이어야_한다() {
        designatedMilk();
        assertThat(codes(validate(milkLine(8)))).containsExactly(PurchasePlanIssueCode.QTY_MISMATCH);
        assertThat(codes(validate(milkLine(10)))).containsExactly(PurchasePlanIssueCode.QTY_MISMATCH);
        PurchaseValidateResponse r = validate(milkLine(8));
        assertThat(r.valid()).isFalse();
        assertThat(r.candidates().get(0).issues().get(0).message()).contains("9개").contains("84,000ml");
    }

    @Test
    void 필요량이_없거나_0인_품목은_계획_전체가_NO_NEED() {
        designatedMilk();
        needQty = BigDecimal.ZERO;
        PurchaseValidateResponse r = validate(milkLine(9));
        assertThat(planCodes(r)).containsExactly(PurchasePlanIssueCode.NO_NEED);
        assertThat(r.valid()).isFalse();
        needQty = null;
        assertThat(planCodes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.NO_NEED);
    }

    // ---- 가격 기준 ----

    @Test
    void 관리_단위당_최대_가격을_넘으면_PRICE_LIMIT_EXCEEDED() {
        config = new InventoryPurchaseConfig("P-1002", null, null, null, new BigDecimal("2.5"), null, null);
        designatedMilk();
        PurchaseValidateResponse r = validate(milkLine(9));
        assertThat(codes(r)).containsExactly(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED);
        assertThat(r.candidates().get(0).issues().get(0).message()).contains("1ml 에 2.6원").contains("2.5원");
        assertThat(r.candidates().get(0).calculated()).isNotNull();   // 실패해도 계산 값은 준다 (AI 가 고칠 수 있게)
    }

    @Test
    void 같은_거래처_마지막_발주보다_허용_상승률_넘게_오르면_PRICE_LIMIT_EXCEEDED() {
        designatedMilk();
        lastPrices.put(SUPPLIER, new BigDecimal("2.3"));   // 2.3 × 1.1 = 2.53 < 2.6
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED);
        lastPrices.put(SUPPLIER, new BigDecimal("2.4"));   // 2.4 × 1.1 = 2.64 ≥ 2.6 → 통과 (경계 아래)
        assertThat(validate(milkLine(9)).valid()).isTrue();
    }

    @Test
    void 상승률은_후보_거래처의_이력으로_보고_등록_안_된_제휴몰은_이력이_없다() {
        designatedSoldOut();
        lastPrices.put(SUPPLIER, new BigDecimal("2.0"));             // 주 거래처 이력은 제휴몰 후보에 쓰지 않는다
        lastPrices.put(MALL_C_SUPPLIER, new BigDecimal("2.3"));      // mall-c 이력: 2.3 × 1.1 = 2.53 < 2.7
        lookedAt(MALL_B, product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        lookedAt(MALL_C, product("C-1", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK),
                at(MALL_C_SUPPLIER, null, "C-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK));
        assertThat(codes(r, 0)).isEmpty();
        assertThat(codes(r, 1)).containsExactly(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED);
        assertThat(r.valid()).isTrue();   // 통과한 후보가 하나 있다
    }

    // ---- 조회 결과와 대조 ----

    @Test
    void 조회하지_않은_상품이나_조회와_다른_값은_PRODUCT_MISMATCH() {
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);   // 조회 기록 없음

        designatedMilk();
        PurchaseValidateResponse r = validate(line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", 9, "10000", 25000, 0, null));
        assertThat(codes(r)).containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);
        assertThat(r.candidates().get(0).issues().get(0).message()).contains("가격");

        assertThat(codes(validate(line("P-1002", "우유 1L x 10개", "OPT-OTHER", 9, "10000", 26000, 0, null))))
                .contains(PurchasePlanIssueCode.PRODUCT_MISMATCH);   // 조회에 없는 옵션
        assertThat(codes(validate(line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", 9, "1000", 26000, 0, null))))
                .contains(PurchasePlanIssueCode.PRODUCT_MISMATCH);   // 포장 수량 다름
    }

    @Test
    void 조회_기록은_쇼핑몰마다_따로라_다른_쇼핑몰에서_조회한_상품은_PRODUCT_MISMATCH() {
        designatedSoldOut();
        looked(product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));   // 주 거래처에서 조회했다
        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK));
        assertThat(codes(r)).containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);
        assertThat(r.candidates().get(0).issues().get(0).message()).contains("조회한 적이 없어요");
    }

    @Test
    void 품절로_조회된_상품을_후보로_넣으면_PRODUCT_MISMATCH() {
        designatedSoldOut();
        assertThat(codes(validate(milkLine(9)))).contains(PurchasePlanIssueCode.PRODUCT_MISMATCH);
    }

    @Test
    void 포장_단위를_바꿀_수_없으면_PACK_UNIT_UNKNOWN() {
        looked(product("P-1002", "우유 1L x 10개", 10, "병", 26000, 0, true, opt("OPT-DEFAULT")));
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.PACK_UNIT_UNKNOWN);
    }

    @Test
    void 옵션이_없는_상품은_optionId_null_만_통과한다() {
        config = new InventoryPurchaseConfig("A-200", null, null, null, null, null, null);
        looked(product("A-200", "우유 1L", 1000, "ml", 2600, 3000, true, List.of()));
        assertThat(validate(PurchaseDesignatedOutcome.OK, "A-200", line("A-200", "우유 1L", null, 84, "1000", 2600, 3000, null)).valid()).isTrue();
        assertThat(codes(validate(PurchaseDesignatedOutcome.OK, "A-200", line("A-200", "우유 1L", "DEFAULT", 84, "1000", 2600, 3000, null))))
                .containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);
    }

    // ---- 지정 상품 · 대안 ----

    @Test
    void 지정_상품이_품절이면_같은_쇼핑몰과_제휴몰_대안_두_개가_통과한다() {
        designatedSoldOut();
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        lookedAt(MALL_B, product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 25000, 3000, true, opt("OPT-B")));

        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OUT_OF_STOCK),
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK));

        assertThat(r.valid()).isTrue();
        assertThat(r.candidates()).allMatch(PurchaseValidateResponse.CandidateResult::valid);
        assertThat(r.candidates().get(0).calculated().totalAmount()).isEqualByComparingTo("228000");   // 9 × 25,000 + 3,000
        assertThat(r.candidates().get(1).calculated().totalAmount()).isEqualByComparingTo("243000");
    }

    @Test
    void 한_후보만_떨어지면_그_후보만_실패하고_계획은_통과한다() {
        designatedSoldOut();
        neededBy = ARRIVAL.minusDays(1);   // 모든 후보가 늦다 → 아래에서 한 후보만 빨리 오게 한다
        lookedAt(MALL_B, new PurchaseLookupResponse.Product("B-1", "냉장 우유 1L x 10개", "가나다 유업", opt("OPT-B"), 10000L, "ml",
                25000L, 3000L, ARRIVAL.minusDays(1), true));
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var early = new PurchasePlanRequest.Candidate(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", "가나다 유업", 9,
                new BigDecimal("10000"), new BigDecimal("25000"), new BigDecimal("3000"), ARRIVAL.minusDays(1), CHECKED, OUT_OF_STOCK);

        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002", early,
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK));
        assertThat(codes(r, 0)).isEmpty();
        assertThat(codes(r, 1)).containsExactly(PurchasePlanIssueCode.ARRIVAL_TOO_LATE);
        assertThat(r.valid()).isTrue();
    }

    @Test
    void 지정_상품이_품절이_아니면_대안_사유가_확인되지_않는다() {
        designatedMilk();   // 재고 있음
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));

        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK));
        assertThat(codes(r)).containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(r.valid()).isFalse();
    }

    @Test
    void 지정_상품_없음이_확인되면_대안_사유_PRODUCT_NOT_FOUND_통과_조회_오류는_사유가_아니다() {
        checks.put(MAIN + "|P-1002", new PurchaseProductCheck(PurchaseLookupStatus.FAILED, "PRODUCT_NOT_FOUND", CHECKED, null));
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.PRODUCT_NOT_FOUND, "P-1002");
        assertThat(validate(PurchaseDesignatedOutcome.PRODUCT_NOT_FOUND, "P-1002",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt)).valid()).isTrue();

        checks.put(MAIN + "|P-1002", new PurchaseProductCheck(PurchaseLookupStatus.FAILED, "LOOKUP_ERROR", CHECKED, null));
        assertThat(codes(validate(PurchaseDesignatedOutcome.PRODUCT_NOT_FOUND, "P-1002",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품_품절은_주_거래처의_지정_상품_조회로만_확인한다() {
        lookedAt(MALL_B, product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, false, opt("OPT-DEFAULT")));   // 제휴몰에서 품절
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        assertThat(codes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품이_가격_기준을_넘으면_대안_사유_PRICE_LIMIT_EXCEEDED_통과() {
        config = new InventoryPurchaseConfig("P-1002", null, null, null, new BigDecimal("2.7"), null, null);
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 28000, 0, true, opt("OPT-DEFAULT")));   // 2.8원 > 2.7
        looked(product("P-3001", "우유 1L x 10개 B", 10000, "ml", 26000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.PRICE_LIMIT_EXCEEDED, "P-1002");
        assertThat(validate(PurchaseDesignatedOutcome.PRICE_LIMIT_EXCEEDED, "P-1002",
                line("P-3001", "우유 1L x 10개 B", "OPT-A", 9, "10000", 26000, 0, alt)).valid()).isTrue();
    }

    @Test
    void 대안_사유가_지정_상품_확인_결과와_다르면_ALTERNATIVE_UNCONFIRMED() {
        designatedSoldOut();
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var other = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.PRODUCT_NOT_FOUND, "P-1002");
        assertThat(codes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, other))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        // 대안 결과인데 사유 없는 후보 · 지정 상품을 대안으로 넣은 후보
        assertThat(codes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, null))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        // designated.productRef 가 설정과 다름
        assertThat(codes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-9999",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0,
                        new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.OUT_OF_STOCK, "P-9999")))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품이_있는데_지정_상품_없음_결과는_ALTERNATIVE_UNCONFIRMED() {
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT, null);
        assertThat(codes(validate(PurchaseDesignatedOutcome.NO_DESIGNATED_PRODUCT, null,
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);

        // 주소만 있는 지정 상품도 지정 상품이다
        config = new InventoryPurchaseConfig(null, "https://shop.example/p/1", null, null, null, null, null);
        assertThat(codes(validate(PurchaseDesignatedOutcome.NO_DESIGNATED_PRODUCT, null,
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품이_없으면_검색으로_고른_상품은_NO_DESIGNATED_PRODUCT_로_통과() {
        config = null;   // 구매 설정 없음 → 대체 조건도 없음
        looked(product("P-3001", "우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT, null);
        assertThat(validate(PurchaseDesignatedOutcome.NO_DESIGNATED_PRODUCT, null,
                line("P-3001", "우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt)).valid()).isTrue();
        // 지정 상품이 없는데 OK 라고 하면 거절
        assertThat(codes(validate(PurchaseDesignatedOutcome.OK, null, line("P-3001", "우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, null))))
                .contains(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품을_쓸_수_있으면_후보는_지정_상품_하나다() {
        designatedMilk();
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        PurchaseValidateResponse r = validate(milkLine(9), line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, null));
        assertThat(codes(r, 0)).isEmpty();
        assertThat(codes(r, 1)).containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        // OK 인데 대안 사유가 있거나 다른 상품이면 거절
        assertThat(codes(validate(line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", 9, "10000", 26000, 0, OUT_OF_STOCK))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(codes(validate(line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, null))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품인데_지정_옵션과_다르면_ALTERNATIVE_UNCONFIRMED() {
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, true,
                List.of(new PurchaseLookupResponse.Option("OPT-DEFAULT", "기본"), new PurchaseLookupResponse.Option("OPT-B", "B"))));
        assertThat(codes(validate(line("P-1002", "우유 1L x 10개", "OPT-B", 9, "10000", 26000, 0, null))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 대체_허용_조건은_상품_이름으로_본다_확인_못_하면_허용하지_않는다() {
        designatedSoldOut();
        looked(product("P-3002", "냉장 우유 900ml x 12개", 10800, "ml", 27000, 0, true, opt("OPT-A")));   // 규격 1L 아님
        assertThat(codes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                line("P-3002", "냉장 우유 900ml x 12개", "OPT-A", 8, "10800", 27000, 0, OUT_OF_STOCK))))
                .containsExactly(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED);

        looked(product("P-3003", "우유 1L x 10개 묶음", 10000, "ml", 27000, 0, true, opt("OPT-A")));   // 보관 방식 글자 없음
        assertThat(codes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                line("P-3003", "우유 1L x 10개 묶음", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK))))
                .containsExactly(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED);

        looked(product("P-3004", "냉장  우유 1 l x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));   // 띄어쓰기 · 대소문자 무시
        assertThat(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                line("P-3004", "냉장  우유 1 l x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK)).valid()).isTrue();
    }

    // ---- 계획 전체 ----

    @Test
    void 작업에_없는_품목_다른_주_거래처는_계획_전체_문제() {
        designatedMilk();
        assertThat(planCodes(validate(99L, SUPPLIER, PurchaseDesignatedOutcome.OK, "P-1002", milkLine(9))))
                .containsExactly(PurchasePlanIssueCode.ITEM_NOT_IN_JOB);
        PurchaseValidateResponse r = validate(MILK, 7L, PurchaseDesignatedOutcome.OK, "P-1002", milkLine(9));
        assertThat(planCodes(r)).containsExactly(PurchasePlanIssueCode.SUPPLIER_MISMATCH);
        assertThat(r.valid()).isFalse();
        assertThat(r.candidates().get(0).valid()).isTrue();   // 후보 자체는 문제없지만 저장할 수 없다
    }

    @Test
    void 후보가_2개보다_많으면_TOO_MANY_CANDIDATES() {
        designatedSoldOut();
        var c = line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK);
        assertThat(planCodes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002", c, c, c)))
                .contains(PurchasePlanIssueCode.TOO_MANY_CANDIDATES);
    }

    @Test
    void 맥락에_없는_쇼핑몰이면_SUPPLIER_MISMATCH() {
        designatedSoldOut();
        assertThat(planCodes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(55L, null, "X-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK))))
                .containsExactly(PurchasePlanIssueCode.SUPPLIER_MISMATCH);
        assertThat(planCodes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(null, "mall-x", "X-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK))))
                .containsExactly(PurchasePlanIssueCode.SUPPLIER_MISMATCH);
    }

    @Test
    void 등록한_제휴몰은_supplierId_와_mallKey_어느_쪽으로_가리켜도_같은_쇼핑몰이다() {
        // 작업을 시작할 때 등록 안 된 제휴몰(mallKey 로 조회 · 후보)이 그사이 거래처로 등록돼도 검증을 통과해야 한다
        designatedSoldOut();
        lastPrices.put(MALL_C_SUPPLIER, new BigDecimal("2.3"));      // mallKey 로 보내도 그 거래처 이력을 본다: 2.53 < 2.7
        lookedAt(MALL_C, product("C-1", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        PurchaseValidateResponse byKey = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(null, "mall-c", "C-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK));
        assertThat(planCodes(byKey)).isEmpty();
        assertThat(codes(byKey)).containsExactly(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED);
        // 같은 상품을 supplierId · mallKey 로 한 번씩 넣으면 같은 쇼핑몰의 같은 상품이다
        lastPrices.clear();
        PurchaseValidateResponse both = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(MALL_C_SUPPLIER, null, "C-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK),
                at(null, "mall-c", "C-1", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK));
        assertThat(codes(both, 0)).isEmpty();
        assertThat(codes(both, 1)).containsExactly(PurchasePlanIssueCode.DUPLICATE_PRODUCT);
    }

    @Test
    void 후보를_만들_수_없는_확인_결과는_계획_전체_문제() {
        designatedMilk();
        assertThat(planCodes(validate(PurchaseDesignatedOutcome.DESIGNATED_URL_ONLY, null, milkLine(9))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        // 단골 가게 결과(MANUAL_SUPPLIER)는 대안 탐색 작업에서만 받는다
        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.MANUAL_SUPPLIER, null, milkLine(9));
        assertThat(planCodes(r)).containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(r.issues().get(0).message()).contains("단골 가게");
    }

    // ---- 단골 가게 대안 탐색 (#423) ----

    static final PurchasePlanRequest.Alternative OWNER_REQUESTED = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.OWNER_REQUESTED, null);

    @Test
    void 대안_탐색은_제휴몰_후보만_사장님_요청_사유로_받고_지정_상품_조회_기록은_보지_않는다() {
        alternatives = true;
        lookedAt(MALL_B, product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 25000, 3000, true, opt("OPT-B")));
        PurchaseValidateResponse ok = validate(PurchaseDesignatedOutcome.MANUAL_SUPPLIER, null,
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OWNER_REQUESTED));
        assertThat(ok.valid()).isTrue();
        assertThat(ok.issues()).isEmpty();
        assertThat(ok.candidates().get(0).calculated().totalAmount()).isEqualByComparingTo("228000");

        // 단골 가게 자신 · 다른 대안 사유 · 사유 없음 · 지정 상품 코드가 있는 결과는 받지 않는다
        looked(product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 25000, 3000, true, opt("OPT-B")));
        PurchaseValidateResponse self = validate(PurchaseDesignatedOutcome.MANUAL_SUPPLIER, null,
                line("B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OWNER_REQUESTED));
        assertThat(planCodes(self)).containsExactly(PurchasePlanIssueCode.SUPPLIER_MISMATCH);
        assertThat(self.issues().get(0).message()).contains("단골 가게 자신");
        assertThat(codes(validate(PurchaseDesignatedOutcome.MANUAL_SUPPLIER, null,
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OUT_OF_STOCK))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(codes(validate(PurchaseDesignatedOutcome.MANUAL_SUPPLIER, null,
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, null))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(codes(validate(PurchaseDesignatedOutcome.MANUAL_SUPPLIER, "P-1002",
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OWNER_REQUESTED))))
                .containsOnly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        // 대체 허용 조건은 대안처럼 본다 (냉장 · 1L 가 이름에 없으면 SUBSTITUTE_NOT_ALLOWED)
        lookedAt(MALL_B, product("B-2", "우유 900ml x 10개", 9000, "ml", 22000, 3000, true, opt("OPT-B")));
        assertThat(codes(validate(PurchaseDesignatedOutcome.MANUAL_SUPPLIER, null,
                at(null, "mall-b", "B-2", "우유 900ml x 10개", "OPT-B", 10, "9000", 22000, 3000, OWNER_REQUESTED))))
                .containsExactly(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED);
    }

    // ---- 쇼핑몰 주 거래처 대안 추천 받기 (#615) ----

    static final PurchasePlanRequest.Alternative OWNER_REQUESTED_FOR_MILK =
            new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.OWNER_REQUESTED, "P-1002");

    @Test
    void 쇼핑몰_주_거래처_대안_탐색은_지정_상품과_OWNER_REQUESTED_대안을_받는다() {
        alternatives = true;
        // 지정 상품 조회 기록은 없다 (사장님 요청이라 확인된 사유가 필요 없다)
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        lookedAt(MALL_B, product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 25000, 3000, true, opt("OPT-B")));

        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OK, "P-1002",
                line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OWNER_REQUESTED_FOR_MILK),
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OWNER_REQUESTED_FOR_MILK));

        assertThat(r.issues()).isEmpty();
        assertThat(r.valid()).isTrue();
        assertThat(codes(r, 0)).isEmpty();
        assertThat(codes(r, 1)).isEmpty();
    }

    @Test
    void 쇼핑몰_대안_탐색에_지정_상품_자신은_후보가_될_수_없다() {
        alternatives = true;
        designatedMilk();
        lookedAt(MALL_B, product("P-1002", "냉장 우유 1L x 10개", 10000, "ml", 25000, 3000, true, opt("OPT-DEFAULT")));

        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OK, "P-1002",
                line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", 9, "10000", 26000, 0, OWNER_REQUESTED_FOR_MILK),
                at(null, "mall-b", "P-1002", "냉장 우유 1L x 10개", "OPT-DEFAULT", 9, "10000", 25000, 3000, OWNER_REQUESTED_FOR_MILK));

        assertThat(codes(r, 0)).containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(codes(r, 1)).isEmpty();   // 같은 상품이어도 다른 쇼핑몰이면 대안이다
    }

    @Test
    void 대안_탐색이_아닌_계획의_OWNER_REQUESTED_는_거절한다() {
        designatedSoldOut();
        lookedAt(MALL_B, product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 25000, 3000, true, opt("OPT-B")));

        assertThat(codes(validate(PurchaseDesignatedOutcome.OK, "P-1002",
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OWNER_REQUESTED_FOR_MILK))))
                .contains(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(codes(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OWNER_REQUESTED_FOR_MILK))))
                .contains(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 대안_탐색_작업은_단골_가게나_지정_상품_OK_결과로만_받는다() {
        alternatives = true;
        designatedSoldOut();
        lookedAt(MALL_B, product("B-1", "냉장 우유 1L x 10개", 10000, "ml", 25000, 3000, true, opt("OPT-B")));
        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002",
                at(null, "mall-b", "B-1", "냉장 우유 1L x 10개", "OPT-B", 9, "10000", 25000, 3000, OUT_OF_STOCK));
        assertThat(planCodes(r)).containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
        assertThat(r.valid()).isFalse();
    }

    @Test
    void 같은_쇼핑몰의_같은_상품_옵션이_두_번이면_둘째_후보에_DUPLICATE_PRODUCT_쇼핑몰이_다르면_괜찮다() {
        designatedSoldOut();
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        lookedAt(MALL_B, product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var mine = line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK);

        PurchaseValidateResponse r = validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002", mine, mine);
        assertThat(codes(r, 0)).isEmpty();
        assertThat(codes(r, 1)).containsExactly(PurchasePlanIssueCode.DUPLICATE_PRODUCT);

        var mallB = at(null, "mall-b", "P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, OUT_OF_STOCK);
        assertThat(validate(PurchaseDesignatedOutcome.OUT_OF_STOCK, "P-1002", mine, mallB).candidates())
                .allMatch(PurchaseValidateResponse.CandidateResult::valid);
    }

    @Test
    void 필요일보다_늦게_오면_ARRIVAL_TOO_LATE() {
        designatedMilk();
        neededBy = ARRIVAL.minusDays(1);
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.ARRIVAL_TOO_LATE);
        neededBy = ARRIVAL;
        assertThat(validate(milkLine(9)).valid()).isTrue();
    }
}
