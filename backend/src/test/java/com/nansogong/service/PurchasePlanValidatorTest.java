package com.nansogong.service;

import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseAlternativeReason;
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
import static org.assertj.core.api.Assertions.tuple;

/**
 * 발주 계획 검사 · 계산 (#305). DB 없이 맥락 · 조회 기록 · 이력 단가만으로 판단한다.
 * 우유(ML): 필요 84,000ml · 지정 상품 P-1002(1L × 10개 = 10,000ml, 26,000원) · 1ml 당 최대 3원 · 상승 10% 까지 · 대체는 1L · 냉장
 */
class PurchasePlanValidatorTest {

    static final long SUPPLIER = 3L;
    static final long MILK = 22L;
    static final long LATTE_MILK = 23L;
    static final OffsetDateTime CHECKED = OffsetDateTime.of(2026, 12, 2, 10, 0, 2, 0, ZoneOffset.ofHours(9));
    static final LocalDate ARRIVAL = LocalDate.of(2026, 12, 3);

    final Map<String, PurchaseProductCheck> checks = new HashMap<>();
    final Map<Long, BigDecimal> lastPrices = new HashMap<>();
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
        checks.put(product.productId(), new PurchaseProductCheck(PurchaseLookupStatus.SUCCEEDED, null, CHECKED, product));
    }

    void designatedMilk() {
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, true, opt("OPT-DEFAULT")));
    }

    static PurchasePlanRequest.Line line(String ref, String name, String option, int qty, String unitsPerOrder, long price,
                                         long shipping, PurchasePlanRequest.Alternative alternative) {
        return new PurchasePlanRequest.Line(MILK, ref, name, option, "가나다 유업", qty, new BigDecimal(unitsPerOrder),
                BigDecimal.valueOf(price), BigDecimal.valueOf(shipping), ARRIVAL, CHECKED, alternative);
    }

    static PurchasePlanRequest.Line milkLine(int qty) {
        return line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", qty, "10000", 26000, 0, null);
    }

    PurchaseValidateResponse validate(PurchasePlanRequest.Line... lines) {
        return validate(SUPPLIER, lines);
    }

    PurchaseValidateResponse validate(long supplierId, PurchasePlanRequest.Line... lines) {
        var inputs = new PurchasePlanValidator.Inputs(SUPPLIER, Map.of(MILK, item(MILK, "우유")), lastPrices, checks::get);
        return PurchasePlanValidator.validate(inputs, new PurchasePlanRequest(supplierId, List.of(lines)));
    }

    PurchaseContextResponse.Item item(long itemId, String name) {
        return new PurchaseContextResponse.Item(itemId, name, ItemUnit.ML, "팩", new BigDecimal("1000"), new BigDecimal("20000"),
                new BigDecimal("12000"), new BigDecimal("116000"), needQty, needQty == null ? null : needQty.divide(new BigDecimal("1000")),
                List.of(), neededBy, config);
    }

    /** 우유 + 라떼용 우유 두 품목 작업 */
    PurchaseValidateResponse validateWithLatteMilk(PurchasePlanRequest.Line... lines) {
        var inputs = new PurchasePlanValidator.Inputs(SUPPLIER, Map.of(MILK, item(MILK, "우유"), LATTE_MILK, item(LATTE_MILK, "라떼용 우유")),
                lastPrices, checks::get);
        return PurchasePlanValidator.validate(inputs, new PurchasePlanRequest(SUPPLIER, List.of(lines)));
    }

    static PurchasePlanRequest.Line latteLine(String ref, String option, PurchasePlanRequest.Alternative alternative) {
        return new PurchasePlanRequest.Line(LATTE_MILK, ref, "우유 1L", option, "가나다 유업", 84, new BigDecimal("1000"),
                new BigDecimal("2600"), new BigDecimal("3000"), ARRIVAL, CHECKED, alternative);
    }

    static List<PurchasePlanIssueCode> codes(PurchaseValidateResponse r) {
        return r.issues().stream().map(PurchaseValidateResponse.Issue::code).toList();
    }

    // ---- 통과 · 계산 ----

    @Test
    void 지정_상품을_필요량만큼_사면_통과하고_금액은_서버가_계산한다() {
        designatedMilk();
        PurchaseValidateResponse r = validate(milkLine(9));   // ⌈84,000 ÷ 10,000⌉ = 9

        assertThat(r.valid()).isTrue();
        assertThat(r.issues()).isEmpty();
        assertThat(r.calculated().items().get(0).lineAmount()).isEqualByComparingTo("234000");
        assertThat(r.calculated().items().get(0).pricePerUnit()).isEqualByComparingTo("2.6");
        assertThat(r.calculated().items().get(0).pricePerUnit().toPlainString()).isEqualTo("2.6");   // 끝 0 · 지수 표기 없음
        assertThat(r.calculated().shippingFeeTotal()).isEqualByComparingTo("0");
        assertThat(r.calculated().totalAmount()).isEqualByComparingTo("234000");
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
        assertThat(r.issues().get(0).message()).contains("9개").contains("84,000ml");
    }

    @Test
    void 필요량이_없거나_0인_품목은_NO_NEED() {
        designatedMilk();
        needQty = BigDecimal.ZERO;
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.NO_NEED);
        needQty = null;
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.NO_NEED);
    }

    // ---- 가격 기준 ----

    @Test
    void 관리_단위당_최대_가격을_넘으면_PRICE_LIMIT_EXCEEDED() {
        config = new InventoryPurchaseConfig("P-1002", null, null, null, new BigDecimal("2.5"), null, null);
        designatedMilk();
        PurchaseValidateResponse r = validate(milkLine(9));
        assertThat(codes(r)).containsExactly(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED);
        assertThat(r.issues().get(0).message()).contains("1ml 에 2.6원").contains("2.5원");
        assertThat(r.calculated()).isNotNull();   // 실패해도 계산 값은 준다 (AI 가 고칠 수 있게)
    }

    @Test
    void 같은_거래처_마지막_발주보다_허용_상승률_넘게_오르면_PRICE_LIMIT_EXCEEDED() {
        designatedMilk();
        lastPrices.put(MILK, new BigDecimal("2.3"));   // 2.3 × 1.1 = 2.53 < 2.6
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED);
        lastPrices.put(MILK, new BigDecimal("2.4"));   // 2.4 × 1.1 = 2.64 ≥ 2.6 → 통과 (경계 아래)
        assertThat(validate(milkLine(9)).valid()).isTrue();
    }

    // ---- 조회 결과와 대조 ----

    @Test
    void 조회하지_않은_상품이나_조회와_다른_값은_PRODUCT_MISMATCH() {
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);   // 조회 기록 없음

        designatedMilk();
        PurchaseValidateResponse r = validate(line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", 9, "10000", 25000, 0, null));
        assertThat(codes(r)).containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);
        assertThat(r.issues().get(0).message()).contains("가격");

        assertThat(codes(validate(line("P-1002", "우유 1L x 10개", "OPT-OTHER", 9, "10000", 26000, 0, null))))
                .contains(PurchasePlanIssueCode.PRODUCT_MISMATCH);   // 조회에 없는 옵션
        assertThat(codes(validate(line("P-1002", "우유 1L x 10개", "OPT-DEFAULT", 9, "1000", 26000, 0, null))))
                .contains(PurchasePlanIssueCode.PRODUCT_MISMATCH);   // 포장 수량 다름
    }

    @Test
    void 품절로_조회된_상품을_계획에_넣으면_PRODUCT_MISMATCH() {
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, false, opt("OPT-DEFAULT")));
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);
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
        assertThat(validate(line("A-200", "우유 1L", null, 84, "1000", 2600, 3000, null)).valid()).isTrue();
        assertThat(codes(validate(line("A-200", "우유 1L", "DEFAULT", 84, "1000", 2600, 3000, null))))
                .containsExactly(PurchasePlanIssueCode.PRODUCT_MISMATCH);
    }

    // ---- 지정 상품 · 대안 ----

    @Test
    void 품절이_확인된_지정_상품_대신_대안을_고르면_통과() {
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, false, opt("OPT-DEFAULT")));   // 지정 상품 품절
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.OUT_OF_STOCK, "P-1002");

        assertThat(validate(line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt)).valid()).isTrue();
    }

    @Test
    void 지정_상품이_품절이_아니면_대안_사유가_확인되지_않는다() {
        designatedMilk();   // 재고 있음
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.OUT_OF_STOCK, "P-1002");

        assertThat(codes(validate(line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품_없음이_확인되면_대안_사유_PRODUCT_NOT_FOUND_통과() {
        checks.put("P-1002", new PurchaseProductCheck(PurchaseLookupStatus.FAILED, "PRODUCT_NOT_FOUND", CHECKED, null));
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.PRODUCT_NOT_FOUND, "P-1002");
        assertThat(validate(line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt)).valid()).isTrue();

        // 조회 오류는 사유가 아니다
        checks.put("P-1002", new PurchaseProductCheck(PurchaseLookupStatus.FAILED, "LOOKUP_ERROR", CHECKED, null));
        assertThat(codes(validate(line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품이_가격_기준을_넘으면_대안_사유_PRICE_LIMIT_EXCEEDED_통과() {
        config = new InventoryPurchaseConfig("P-1002", null, null, null, new BigDecimal("2.7"), null, null);
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 28000, 0, true, opt("OPT-DEFAULT")));   // 2.8원 > 2.7
        looked(product("P-3001", "우유 1L x 10개 B", 10000, "ml", 26000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.PRICE_LIMIT_EXCEEDED, "P-1002");
        assertThat(validate(line("P-3001", "우유 1L x 10개 B", "OPT-A", 9, "10000", 26000, 0, alt)).valid()).isTrue();
    }

    @Test
    void 지정_상품이_있는데_지정_상품_없음_사유는_ALTERNATIVE_UNCONFIRMED() {
        looked(product("P-3001", "냉장 우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT, null);
        assertThat(codes(validate(line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);

        // 주소만 있는 지정 상품도 지정 상품이다
        config = new InventoryPurchaseConfig(null, "https://shop.example/p/1", null, null, null, null, null);
        assertThat(codes(validate(line("P-3001", "냉장 우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED);
    }

    @Test
    void 지정_상품이_없으면_검색으로_고른_상품은_NO_DESIGNATED_PRODUCT_로_통과() {
        config = null;   // 구매 설정 없음 → 대체 조건도 없음
        looked(product("P-3001", "우유 1L x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT, null);
        assertThat(validate(line("P-3001", "우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, alt)).valid()).isTrue();
        // 사유 없이 고르면 거절
        assertThat(codes(validate(line("P-3001", "우유 1L x 10개", "OPT-A", 9, "10000", 27000, 0, null))))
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
        looked(product("P-1002", "우유 1L x 10개", 10000, "ml", 26000, 0, false, opt("OPT-DEFAULT")));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.OUT_OF_STOCK, "P-1002");

        looked(product("P-3002", "냉장 우유 900ml x 12개", 10800, "ml", 27000, 0, true, opt("OPT-A")));   // 규격 1L 아님
        assertThat(codes(validate(line("P-3002", "냉장 우유 900ml x 12개", "OPT-A", 8, "10800", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED);

        looked(product("P-3003", "우유 1L x 10개 묶음", 10000, "ml", 27000, 0, true, opt("OPT-A")));   // 보관 방식 글자 없음
        assertThat(codes(validate(line("P-3003", "우유 1L x 10개 묶음", "OPT-A", 9, "10000", 27000, 0, alt))))
                .containsExactly(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED);

        looked(product("P-3004", "냉장  우유 1 l x 10개", 10000, "ml", 27000, 0, true, opt("OPT-A")));   // 띄어쓰기 · 대소문자 무시
        assertThat(validate(line("P-3004", "냉장  우유 1 l x 10개", "OPT-A", 9, "10000", 27000, 0, alt)).valid()).isTrue();
    }

    // ---- 작업 범위 ----

    @Test
    void 작업에_없는_품목_같은_품목_두_번_다른_거래처는_거절() {
        designatedMilk();
        var other = new PurchasePlanRequest.Line(99L, "P-1002", "우유 1L x 10개", "OPT-DEFAULT", "가나다 유업", 9, new BigDecimal("10000"),
                new BigDecimal("26000"), BigDecimal.ZERO, ARRIVAL, CHECKED, null);
        assertThat(codes(validate(milkLine(9), other))).containsExactly(PurchasePlanIssueCode.ITEM_NOT_IN_JOB);
        assertThat(codes(validate(milkLine(9), milkLine(9)))).containsExactly(PurchasePlanIssueCode.ITEM_NOT_IN_JOB);
        assertThat(codes(validate(7L, milkLine(9)))).containsExactly(PurchasePlanIssueCode.SUPPLIER_MISMATCH);
    }

    @Test
    void 다른_품목이_같은_상품_옵션을_고르면_둘째_줄에_DUPLICATE_PRODUCT() {
        config = null;
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT, null);
        looked(product("A-200", "우유 1L", 1000, "ml", 2600, 3000, true, List.of()));   // 옵션 없는 상품: null 끼리도 같은 옵션
        PurchaseValidateResponse r = validateWithLatteMilk(line("A-200", "우유 1L", null, 84, "1000", 2600, 3000, alt),
                latteLine("A-200", null, alt));
        assertThat(r.valid()).isFalse();
        assertThat(r.issues()).extracting(PurchaseValidateResponse.Issue::code, PurchaseValidateResponse.Issue::itemId)
                .containsExactly(tuple(PurchasePlanIssueCode.DUPLICATE_PRODUCT, LATTE_MILK));

        // 같은 상품이라도 옵션이 다르면 다른 줄이다
        looked(product("A-300", "우유 1L", 1000, "ml", 2600, 3000, true,
                List.of(new PurchaseLookupResponse.Option("OPT-A", "일반"), new PurchaseLookupResponse.Option("OPT-B", "저지방"))));
        assertThat(validateWithLatteMilk(line("A-300", "우유 1L", "OPT-A", 84, "1000", 2600, 3000, alt),
                latteLine("A-300", "OPT-B", alt)).valid()).isTrue();
    }

    @Test
    void 필요일보다_늦게_오면_ARRIVAL_TOO_LATE() {
        designatedMilk();
        neededBy = ARRIVAL.minusDays(1);
        assertThat(codes(validate(milkLine(9)))).containsExactly(PurchasePlanIssueCode.ARRIVAL_TOO_LATE);
        neededBy = ARRIVAL;
        assertThat(validate(milkLine(9)).valid()).isTrue();
    }

    @Test
    void 총액은_줄_금액_합_더하기_줄마다_배송비() {
        config = null;
        looked(product("A-200", "우유 1L", 1000, "ml", 2600, 3000, true, List.of()));
        var alt = new PurchasePlanRequest.Alternative(PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT, null);
        PurchaseValidateResponse r = validate(line("A-200", "우유 1L", null, 84, "1000", 2600, 3000, alt));
        assertThat(r.valid()).isTrue();
        assertThat(r.calculated().shippingFeeTotal()).isEqualByComparingTo("3000");
        assertThat(r.calculated().totalAmount()).isEqualByComparingTo("221400");   // 84 × 2,600 + 3,000
    }
}
