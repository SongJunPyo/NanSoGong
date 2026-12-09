package com.nansogong.service;

import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseAlternativeReason;
import com.nansogong.model.PurchaseDesignatedOutcome;
import com.nansogong.model.PurchasePlanIssueCode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * 발주 계획 검사 · 계산 (#305 · #463, 품목 하나의 후보 목록). DB · 외부 호출 없이 맥락 · 조회 기록 · 이력 단가만 보고 판단한다 (단위 테스트 대상).
 * 숫자는 후보 값으로 계산한다: 줄 금액 = qty × unitPrice, 관리 단위당 가격 = unitPrice ÷ unitsPerOrder (소수 넷째 자리 HALF_UP),
 * 총액 = 줄 금액 + 배송비. 후보 값이 조회 결과와 다르면 PRODUCT_MISMATCH 가 함께 나오므로 계산 값은 그대로 믿지 않는다.
 * 계획 전체의 문제(issues)와 후보마다의 문제(candidates[].issues)를 나눈다. 통과한 후보가 하나라도 있고 전체 문제가 없으면 valid.
 */
final class PurchasePlanValidator {

    static final int PRICE_SCALE = 4;
    /** 후보 수 상한: 지정 상품이면 1개, 대안이면 최대 2개 (#452 · #457) */
    static final int MAX_CANDIDATES = 2;

    private PurchasePlanValidator() {
    }

    /**
     * @param supplierId     작업의 주 거래처
     * @param item           작업 품목의 맥락
     * @param partnerMalls   이 작업에서 대안을 찾을 수 있는 제휴 쇼핑몰 (맥락과 같다)
     * @param lastUnitPrices 거래처 번호 → 그 거래처에서 이 품목을 마지막으로 산 관리 단위당 단가 (없으면 빠진다)
     * @param checks         이 작업에서 처리한 상품 조회 기록 ((쇼핑몰 키, 상품 코드) → 마지막 결과, 없으면 null).
     *                       쇼핑몰 키는 {@link PurchaseProductLookupService#shopKey}
     * @param alternatives   "대안 추천 받기" 작업 (#423 · #615). 단골 가게면 designated = MANUAL_SUPPLIER 이고 후보는 제휴몰에서만,
     *                       쇼핑몰이면 designated = 지정 상품 OK 이고 후보는 주 거래처 쇼핑몰 · 제휴몰의 사장님 요청(OWNER_REQUESTED) 대안
     */
    record Inputs(Long supplierId, PurchaseContextResponse.Item item, List<PurchaseContextResponse.PartnerMall> partnerMalls,
                  Map<Long, BigDecimal> lastUnitPrices, BiFunction<String, String, PurchaseProductCheck> checks, boolean alternatives) {

        Inputs(Long supplierId, PurchaseContextResponse.Item item, List<PurchaseContextResponse.PartnerMall> partnerMalls,
               Map<Long, BigDecimal> lastUnitPrices, BiFunction<String, String, PurchaseProductCheck> checks) {
            this(supplierId, item, partnerMalls, lastUnitPrices, checks, false);
        }

        String mainShop() {
            return PurchaseProductLookupService.shopKey(supplierId, null);
        }

        /** 이 작업에서 후보를 받을 수 있는 쇼핑몰 키: 주 거래처(includeMain) + 제휴몰 (제휴몰은 등록 여부와 관계없이 mallKey). 단골 가게 대안 탐색은 제휴몰만 */
        Set<String> allowedShops(boolean includeMain) {
            Set<String> shops = new HashSet<>();
            if (includeMain) {
                shops.add(mainShop());
            }
            partnerMalls.forEach(mall -> shops.add(PurchaseProductLookupService.shopKey(null, mall.mallKey())));
            return shops;
        }

        /**
         * 후보의 쇼핑몰 키. 제휴몰은 supplierId · mallKey 어느 쪽으로 가리켜도 mallKey 하나로 본다
         * (작업 도중 그 제휴몰이 거래처로 등록돼도 같은 쇼핑몰이다). 주 거래처 · 맥락에 없는 쇼핑몰은 보낸 값 그대로
         */
        String shopOf(PurchasePlanRequest.Candidate candidate) {
            if (supplierId.equals(candidate.supplierId())) {
                return mainShop();
            }
            return partnerOf(partnerMalls, candidate.supplierId(), candidate.mallKey())
                    .map(mall -> PurchaseProductLookupService.shopKey(null, mall.mallKey()))
                    .orElseGet(() -> PurchaseProductLookupService.shopKey(candidate.supplierId(), candidate.mallKey()));
        }

        /** 후보의 거래처 번호 (가격 이력용). mallKey 로 가리킨 제휴몰이 그사이 거래처가 됐으면 그 번호, 등록 안 된 제휴몰은 null */
        Long supplierOf(PurchasePlanRequest.Candidate candidate) {
            if (candidate.supplierId() != null) {
                return candidate.supplierId();
            }
            return partnerOf(partnerMalls, null, candidate.mallKey()).map(PurchaseContextResponse.PartnerMall::supplierId).orElse(null);
        }
    }

    /** 맥락의 제휴몰 중 supplierId(있으면) 또는 mallKey 로 가리킨 곳 */
    static Optional<PurchaseContextResponse.PartnerMall> partnerOf(List<PurchaseContextResponse.PartnerMall> partnerMalls,
                                                                   Long supplierId, String mallKey) {
        return partnerMalls.stream()
                .filter(mall -> supplierId != null ? supplierId.equals(mall.supplierId()) : mallKey != null && mallKey.equals(mall.mallKey()))
                .findFirst();
    }

    static PurchaseValidateResponse validate(Inputs in, PurchasePlanRequest plan) {
        PurchaseContextResponse.Item item = in.item();
        String name = item.name();
        List<PurchaseValidateResponse.Issue> issues = new ArrayList<>();
        if (!item.itemId().equals(plan.itemId())) {
            issues.add(issue(PurchasePlanIssueCode.ITEM_NOT_IN_JOB, "이 발주 추천의 품목(" + name + ")이 아니에요"));
        }
        PurchasePlanRequest.Designated designated = plan.designated();
        if (!in.supplierId().equals(designated.supplierId())) {
            issues.add(issue(PurchasePlanIssueCode.SUPPLIER_MISMATCH, name + "의 주 거래처가 아니에요"));
        }
        if (plan.candidates().size() > MAX_CANDIDATES) {
            issues.add(issue(PurchasePlanIssueCode.TOO_MANY_CANDIDATES, "후보는 " + MAX_CANDIDATES + "개까지예요"));
        }
        BigDecimal need = item.needQty();
        if (need == null || need.signum() <= 0) {
            issues.add(issue(PurchasePlanIssueCode.NO_NEED, name + "은(는) 지금 더 살 필요가 없어요"));
        }
        PurchaseDesignatedOutcome outcome = designated.outcome();
        boolean manual = outcome == PurchaseDesignatedOutcome.MANUAL_SUPPLIER;
        if (manual && !in.alternatives()) {
            // 단골 가게 결과는 대안 탐색 작업에서만 (#423)
            issues.add(issue(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED, name + "은(는) 단골 가게 대안 탐색 작업이 아니에요"));
        } else if (in.alternatives() && !manual && outcome != PurchaseDesignatedOutcome.OK) {
            // 대안 추천 받기는 주 거래처 줄만 있는 제안에서 시작한다: 단골 가게 또는 지정 상품 OK (#615)
            issues.add(issue(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED, name + "의 대안 탐색은 지정 상품 확인 결과가 "
                    + PurchaseDesignatedOutcome.MANUAL_SUPPLIER + " 또는 " + PurchaseDesignatedOutcome.OK + " 여야 해요"));
        } else if (!manual && outcome != PurchaseDesignatedOutcome.OK && outcome.alternativeReason() == null) {
            issues.add(issue(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED, name + "의 지정 상품 확인 결과(" + outcome + ")로는 후보를 만들 수 없어요"));
        }
        Set<String> allowed = in.allowedShops(!(manual && in.alternatives()));
        for (int i = 0; i < plan.candidates().size(); i++) {
            PurchasePlanRequest.Candidate candidate = plan.candidates().get(i);
            if (!allowed.contains(in.shopOf(candidate))) {
                issues.add(issue(PurchasePlanIssueCode.SUPPLIER_MISMATCH, manual && in.alternatives() && in.mainShop().equals(in.shopOf(candidate))
                        ? "후보 " + (i + 1) + "은(는) 단골 가게 자신이에요. 대안은 제휴 쇼핑몰에서만 찾아요"
                        : "후보 " + (i + 1) + "의 쇼핑몰은 이 추천에서 찾을 수 없는 곳이에요"));
            }
        }

        Optional<String> designatedProblem = designatedProblem(in, designated);
        Set<List<String>> products = new HashSet<>();   // [쇼핑몰, 상품 코드, 옵션]
        List<PurchaseValidateResponse.CandidateResult> results = new ArrayList<>();
        for (int i = 0; i < plan.candidates().size(); i++) {
            PurchasePlanRequest.Candidate candidate = plan.candidates().get(i);
            List<PurchaseValidateResponse.Issue> found = new ArrayList<>();
            BigDecimal lineAmount = candidate.unitPrice().multiply(BigDecimal.valueOf(candidate.qty()));
            BigDecimal pricePerUnit = perUnit(candidate.unitPrice(), candidate.unitsPerOrder());
            var calculated = new PurchaseValidateResponse.Calculated(plain(lineAmount), plain(pricePerUnit),
                    plain(lineAmount.add(candidate.shippingFee())));
            if (!products.add(Arrays.asList(in.shopOf(candidate), candidate.productRef(), candidate.optionId()))) {
                found.add(issue(PurchasePlanIssueCode.DUPLICATE_PRODUCT, name + "의 앞 후보와 같은 상품(" + candidate.productRef() + ")이에요"));
            }
            checkCandidate(in, candidate, pricePerUnit, found);
            checkDesignated(in, designated, designatedProblem, candidate, i, found);
            results.add(new PurchaseValidateResponse.CandidateResult(found.isEmpty(), List.copyOf(found), calculated));
        }
        boolean valid = issues.isEmpty() && results.stream().anyMatch(PurchaseValidateResponse.CandidateResult::valid);
        return new PurchaseValidateResponse(valid, List.copyOf(issues), List.copyOf(results));
    }

    private static void checkCandidate(Inputs in, PurchasePlanRequest.Candidate candidate, BigDecimal pricePerUnit,
                                       List<PurchaseValidateResponse.Issue> issues) {
        PurchaseContextResponse.Item item = in.item();
        String name = item.name();
        String unit = unitLabel(item.unit());

        // 1. 상품 = 이 작업에서 그 쇼핑몰로 조회한 결과 그대로
        PurchaseProductCheck check = in.checks().apply(in.shopOf(candidate), candidate.productRef());
        if (check == null) {
            issues.add(issue(PurchasePlanIssueCode.PRODUCT_MISMATCH, name + "의 상품(" + candidate.productRef() + ")을 조회한 적이 없어요"));
        } else if (!check.orderable()) {
            issues.add(issue(PurchasePlanIssueCode.PRODUCT_MISMATCH, name + "의 상품(" + candidate.productRef() + ")은 지금 주문할 수 없어요"));
        } else {
            checkSameAsLookup(item, candidate, check.product(), check, issues);
        }

        // 2. 수량 = ⌈필요량 ÷ 상품 1개의 양⌉ (필요량이 없으면 계획 전체 문제 NO_NEED)
        BigDecimal need = item.needQty();
        if (need != null && need.signum() > 0) {
            BigDecimal expected = need.divide(candidate.unitsPerOrder(), 0, RoundingMode.CEILING);
            if (BigDecimal.valueOf(candidate.qty()).compareTo(expected) != 0) {
                issues.add(issue(PurchasePlanIssueCode.QTY_MISMATCH,
                        name + "은(는) " + num(expected) + "개를 주문해야 필요량(" + num(need) + unit + ")을 채워요"));
            }
        }

        // 3. 가격 기준 (관리 단위당 최대 가격 · 같은 거래처 마지막 발주 대비 상승률. 등록 안 된 제휴몰은 이력이 없다)
        Long priceSupplier = in.supplierOf(candidate);
        BigDecimal last = priceSupplier == null ? null : in.lastUnitPrices().get(priceSupplier);
        priceProblem(item.purchaseConfig(), last, pricePerUnit, name, unit)
                .ifPresent(message -> issues.add(issue(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED, message)));

        // 4. 도착일
        LocalDate neededBy = item.neededBy();
        if (neededBy != null && candidate.expectedArrival().isAfter(neededBy)) {
            issues.add(issue(PurchasePlanIssueCode.ARRIVAL_TOO_LATE,
                    name + "은(는) " + candidate.expectedArrival() + "에 와서 필요한 날(" + neededBy + ")보다 늦어요"));
        }
    }

    /** 후보의 상품 값이 조회 결과와 같은지. 포장을 관리 단위로 못 바꾸면 PACK_UNIT_UNKNOWN */
    private static void checkSameAsLookup(PurchaseContextResponse.Item item, PurchasePlanRequest.Candidate line,
                                          PurchaseLookupResponse.Product product, PurchaseProductCheck check,
                                          List<PurchaseValidateResponse.Issue> issues) {
        List<String> diffs = new ArrayList<>();
        if (!same(product.name(), line.productName())) diffs.add("상품명");
        if (!same(product.sellerName(), line.sellerName())) diffs.add("판매자");
        if (!sameAmount(product.price(), line.unitPrice())) diffs.add("가격");
        if (!sameAmount(product.shippingFee(), line.shippingFee())) diffs.add("배송비");
        if (!line.expectedArrival().equals(product.expectedDeliveryDate())) diffs.add("도착 예정일");
        if (check.finishedAt() == null || !check.finishedAt().toInstant().equals(line.checkedAt().toInstant())) diffs.add("조회 시각");
        List<PurchaseLookupResponse.Option> options = product.options() == null ? List.of() : product.options();
        boolean optionOk = options.isEmpty() ? line.optionId() == null
                : options.stream().anyMatch(option -> option.optionId() != null && option.optionId().equals(line.optionId()));
        if (!optionOk) diffs.add("옵션");

        Optional<BigDecimal> units = unitsPerPack(item.unit(), product.packQty(), product.packUnit());
        if (units.isEmpty()) {
            issues.add(issue(PurchasePlanIssueCode.PACK_UNIT_UNKNOWN, item.name() + "의 상품 포장 단위("
                    + product.packUnit() + ")를 " + unitLabel(item.unit()) + " 로 바꿀 수 없어요"));
        } else if (units.get().compareTo(line.unitsPerOrder()) != 0) {
            diffs.add("포장 수량");
        }
        if (!diffs.isEmpty()) {
            issues.add(issue(PurchasePlanIssueCode.PRODUCT_MISMATCH,
                    item.name() + "의 " + String.join(" · ", diffs) + "이(가) 조회한 상품과 달라요"));
        }
    }

    /**
     * 지정 상품 확인 결과(designated)가 구매 설정 · 이 작업의 지정 상품 조회 기록과 맞는지. 안 맞으면 그 이유 (후보마다 ALTERNATIVE_UNCONFIRMED 로 붙는다).
     * - NO_DESIGNATED_PRODUCT: 지정 상품(코드 · 주소)이 없어야 하고 productRef 도 null
     * - 그 밖: productRef 가 설정의 지정 상품 코드와 같아야 한다. 대안 사유면 그 사유가 주 거래처 지정 상품 조회 기록으로 확인돼야 한다
     */
    private static Optional<String> designatedProblem(Inputs in, PurchasePlanRequest.Designated designated) {
        PurchaseContextResponse.Item item = in.item();
        String name = item.name();
        InventoryPurchaseConfig config = item.purchaseConfig();
        String configured = config == null ? null : config.productRef();
        boolean hasDesignated = config != null && (config.productRef() != null || config.productUrl() != null);
        PurchaseDesignatedOutcome outcome = designated.outcome();
        if (outcome == PurchaseDesignatedOutcome.MANUAL_SUPPLIER) {
            // 단골 가게는 온라인 지정 상품이 없다. 대안 사유(OWNER_REQUESTED)는 사장님 요청이라 조회 기록으로 확인하지 않는다
            return designated.productRef() != null ? Optional.of(name + "의 단골 가게 대안 탐색은 지정 상품 코드가 없어야 해요") : Optional.empty();
        }
        if (outcome == PurchaseDesignatedOutcome.NO_DESIGNATED_PRODUCT) {
            return hasDesignated || designated.productRef() != null
                    ? Optional.of(name + "은(는) 지정 상품이 있어요. 지정 상품부터 확인해야 해요") : Optional.empty();
        }
        PurchaseAlternativeReason reason = outcome.alternativeReason();
        if (outcome != PurchaseDesignatedOutcome.OK && reason == null) {
            return Optional.empty();   // 계획 전체 문제로 따로 알렸다
        }
        if (configured == null) {
            return Optional.of(name + "은(는) 지정 상품 코드가 없어 지정 상품 확인 결과가 " + PurchaseDesignatedOutcome.NO_DESIGNATED_PRODUCT + " 여야 해요");
        }
        if (!configured.equals(designated.productRef())) {
            return Optional.of(name + "의 지정 상품은 " + configured + " 이에요");
        }
        return outcome == PurchaseDesignatedOutcome.OK ? Optional.empty()
                : confirmReason(in, reason, in.checks().apply(in.mainShop(), configured));
    }

    /** 후보가 지정 상품 확인 결과와 맞는지 · 대안이면 대체 허용 조건에 맞는지 */
    private static void checkDesignated(Inputs in, PurchasePlanRequest.Designated designated, Optional<String> designatedProblem,
                                        PurchasePlanRequest.Candidate candidate, int index, List<PurchaseValidateResponse.Issue> issues) {
        PurchaseContextResponse.Item item = in.item();
        String name = item.name();
        InventoryPurchaseConfig config = item.purchaseConfig();
        String configured = config == null ? null : config.productRef();
        boolean isDesignatedProduct = in.mainShop().equals(in.shopOf(candidate)) && configured != null && configured.equals(candidate.productRef());
        PurchaseDesignatedOutcome outcome = designated.outcome();
        PurchasePlanRequest.Alternative alternative = candidate.alternative();
        designatedProblem.ifPresent(message -> issues.add(unconfirmed(message)));

        if (outcome == PurchaseDesignatedOutcome.OK && in.alternatives()) {
            // 쇼핑몰 주 거래처 "대안 추천 받기" (#615): 후보는 모두 사장님 요청 대안이고, 주 거래처의 지정 상품 자신은 안 된다
            if (alternative == null || alternative.reason() != PurchaseAlternativeReason.OWNER_REQUESTED
                    || !Objects.equals(alternative.designatedProductRef(), designated.productRef())) {
                issues.add(unconfirmed(name + "의 대안 추천은 사장님 요청(" + PurchaseAlternativeReason.OWNER_REQUESTED + ") 대안이어야 해요"));
            } else if (isDesignatedProduct) {
                issues.add(unconfirmed(name + "의 지정 상품(" + configured + ")은 대안이 될 수 없어요. 다른 쇼핑몰의 같은 상품은 돼요"));
            } else {
                substituteProblem(config, candidate.productName(), name)
                        .ifPresent(message -> issues.add(issue(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED, message)));
            }
            return;
        }
        if (outcome == PurchaseDesignatedOutcome.OK) {
            if (alternative != null) {
                issues.add(unconfirmed(name + "은(는) 지정 상품을 쓸 수 있는데 대안 사유가 적혀 있어요"));
            } else if (index > 0) {
                issues.add(unconfirmed(name + "은(는) 지정 상품을 쓸 수 있어 후보가 지정 상품 하나여야 해요"));
            } else if (!isDesignatedProduct) {
                issues.add(unconfirmed(name + "의 지정 상품(" + configured + ")이 아니에요. 대안이면 사유를 적어야 해요"));
            } else if (config.optionId() != null && !config.optionId().equals(candidate.optionId())) {
                issues.add(unconfirmed(name + "의 지정 옵션(" + config.optionId() + ")과 달라요"));
            }
            return;
        }
        PurchaseAlternativeReason reason = outcome == PurchaseDesignatedOutcome.MANUAL_SUPPLIER
                ? PurchaseAlternativeReason.OWNER_REQUESTED : outcome.alternativeReason();
        if (reason == null) {
            return;   // 계획 전체 문제로 따로 알렸다
        }
        if (alternative == null) {
            issues.add(unconfirmed(name + "의 지정 상품을 쓸 수 없다고 했는데 이 후보에 대안 사유가 없어요"));
            return;
        }
        if (alternative.reason() != reason || !Objects.equals(alternative.designatedProductRef(), designated.productRef())) {
            issues.add(unconfirmed(name + "의 대안 사유가 지정 상품 확인 결과(" + outcome + ")와 달라요"));
            return;
        }
        if (isDesignatedProduct) {
            issues.add(unconfirmed(name + "은(는) 지정 상품을 골랐는데 대안 사유가 적혀 있어요"));
            return;
        }
        substituteProblem(config, candidate.productName(), name)
                .ifPresent(message -> issues.add(issue(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED, message)));
    }

    /** 대안 사유가 지정 상품 조회 기록으로 확인되지 않으면 그 이유. 확인되면 빈 값 */
    private static Optional<String> confirmReason(Inputs in, PurchaseAlternativeReason reason, PurchaseProductCheck designated) {
        PurchaseContextResponse.Item item = in.item();
        String name = item.name();
        if (designated == null) {
            return Optional.of(name + "의 지정 상품을 이 추천에서 조회한 적이 없어요");
        }
        boolean confirmed = switch (reason) {
            case OUT_OF_STOCK -> designated.outOfStock();
            case PRODUCT_NOT_FOUND -> designated.notFound();
            case PRICE_LIMIT_EXCEEDED -> designated.orderable() && designated.product().price() != null && unitsPerPack(item.unit(), designated.product().packQty(), designated.product().packUnit())
                    .flatMap(units -> priceProblem(item.purchaseConfig(), in.lastUnitPrices().get(in.supplierId()),
                            perUnit(BigDecimal.valueOf(designated.product().price()), units), name, unitLabel(item.unit())))
                    .isPresent();
            case ARRIVAL_TOO_LATE -> designated.orderable() && item.neededBy() != null
                    && designated.product().expectedDeliveryDate() != null
                    && designated.product().expectedDeliveryDate().isAfter(item.neededBy());
            case NO_DESIGNATED_PRODUCT, OWNER_REQUESTED -> false;   // 앞에서 따로 본다 (조회 기록으로 확인하는 사유가 아니다)
        };
        return confirmed ? Optional.empty() : Optional.of(name + "의 지정 상품 조회 결과로는 대안 사유(" + reason + ")가 확인되지 않아요");
    }

    /** 가격 기준을 넘으면 그 문장 */
    static Optional<String> priceProblem(InventoryPurchaseConfig config, BigDecimal lastUnitPrice, BigDecimal pricePerUnit,
                                         String name, String unit) {
        if (config == null) {
            return Optional.empty();
        }
        if (config.maxUnitPrice() != null && pricePerUnit.compareTo(config.maxUnitPrice()) > 0) {
            return Optional.of(name + "은(는) 1" + unit + " 에 " + num(pricePerUnit) + "원이라 정한 최대 가격(" + num(config.maxUnitPrice()) + "원)을 넘어요");
        }
        BigDecimal rate = config.allowedPriceIncreaseRate();
        if (rate != null && lastUnitPrice != null && lastUnitPrice.signum() > 0) {
            BigDecimal limit = lastUnitPrice.multiply(BigDecimal.ONE.add(rate));
            if (pricePerUnit.compareTo(limit) > 0) {
                return Optional.of(name + "은(는) 1" + unit + " 에 " + num(pricePerUnit) + "원이라 지난 발주(" + num(lastUnitPrice)
                        + "원)보다 " + num(rate.movePointRight(2)) + "% 넘게 올랐어요");
            }
        }
        return Optional.empty();
    }

    /**
     * 대체 허용 조건 (정하지 않았으면 제한 없음). 조회 결과에 브랜드 · 규격 · 보관 칸이 없어 상품 이름으로 본다:
     * 브랜드 · 규격은 목록 중 하나가 이름에 있어야 하고(띄어쓰기 · 대소문자 무시), 보관 방식은 이름의 냉장 · 냉동 · 상온/실온 글자로 본다.
     * 확인할 수 없으면 허용하지 않는다
     */
    static Optional<String> substituteProblem(InventoryPurchaseConfig config, String productName, String name) {
        InventoryPurchaseConfig.Substitutes s = config == null ? null : config.substitutes();
        if (s == null) {
            return Optional.empty();
        }
        String text = squash(productName);
        if (s.brands() != null && !s.brands().isEmpty() && s.brands().stream().noneMatch(b -> text.contains(squash(b)))) {
            return Optional.of(name + "의 대안 상품이 허용한 브랜드(" + String.join(", ", s.brands()) + ")가 아니에요");
        }
        if (s.specs() != null && !s.specs().isEmpty() && s.specs().stream().noneMatch(spec -> text.contains(squash(spec)))) {
            return Optional.of(name + "의 대안 상품이 허용한 규격(" + String.join(", ", s.specs()) + ")이 아니에요");
        }
        if (s.storageTypes() != null && !s.storageTypes().isEmpty()
                && s.storageTypes().stream().noneMatch(type -> storageWords(type).stream().anyMatch(text::contains))) {
            return Optional.of(name + "의 대안 상품 보관 방식을 상품 이름으로 확인할 수 없어요");
        }
        return Optional.empty();
    }

    private static List<String> storageWords(InventoryPurchaseConfig.StorageType type) {
        return switch (type) {
            case REFRIGERATED -> List.of("냉장");
            case FROZEN -> List.of("냉동");
            case ROOM -> List.of("상온", "실온");
        };
    }

    /**
     * 상품 포장(packQty · packUnit)을 품목 관리 단위 수량으로. 예) 1 · kg → G 1000, 10000 · ml → ML 10000.
     * 단위가 품목과 맞지 않거나 모르면 빈 값
     */
    static Optional<BigDecimal> unitsPerPack(ItemUnit unit, Long packQty, String packUnit) {
        if (unit == null || packQty == null || packQty <= 0 || packUnit == null) {
            return Optional.empty();
        }
        String u = packUnit.strip().toLowerCase(Locale.ROOT);
        BigDecimal factor = switch (unit) {
            case G -> u.equals("g") ? BigDecimal.ONE : u.equals("kg") ? BigDecimal.valueOf(1000) : null;
            case ML -> u.equals("ml") ? BigDecimal.ONE : u.equals("l") ? BigDecimal.valueOf(1000) : null;
            case EA -> u.equals("ea") || u.equals("개") ? BigDecimal.ONE : null;
        };
        return factor == null ? Optional.empty() : Optional.of(BigDecimal.valueOf(packQty).multiply(factor));
    }

    /** 관리 단위 1당 가격 = 가격 ÷ 상품 1개의 양, 소수 넷째 자리 HALF_UP */
    static BigDecimal perUnit(BigDecimal price, BigDecimal unitsPerOrder) {
        return price.divide(unitsPerOrder, PRICE_SCALE, RoundingMode.HALF_UP);
    }

    /** 소수 끝 0 을 지운다 (24.5000 → 24.5, 100.0000 → 100). 지수 표기(1E+2)가 되지 않게 소수 자릿수는 0 아래로 내리지 않는다 */
    static BigDecimal plain(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && a.strip().equals(b.strip());
    }

    private static boolean sameAmount(Long expected, BigDecimal actual) {
        return expected != null && actual != null && BigDecimal.valueOf(expected).compareTo(actual) == 0;
    }

    private static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    static String unitLabel(ItemUnit unit) {
        if (unit == null) {
            return "";
        }
        return switch (unit) {
            case G -> "g";
            case ML -> "ml";
            case EA -> "개";
        };
    }

    private static String num(BigDecimal value) {
        return new DecimalFormat("#,##0.####").format(value);
    }

    private static PurchaseValidateResponse.Issue unconfirmed(String message) {
        return issue(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED, message);
    }

    private static PurchaseValidateResponse.Issue issue(PurchasePlanIssueCode code, String message) {
        return new PurchaseValidateResponse.Issue(code, message);
    }
}
