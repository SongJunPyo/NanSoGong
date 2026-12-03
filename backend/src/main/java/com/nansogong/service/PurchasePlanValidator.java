package com.nansogong.service;

import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseAlternativeReason;
import com.nansogong.model.PurchasePlanIssueCode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 발주 계획 검사 · 계산 (#305). DB · 외부 호출 없이 맥락 · 조회 기록 · 이력 단가만 보고 판단한다 (단위 테스트 대상).
 * 숫자는 계획 값으로 계산한다: 줄 금액 = qty × unitPrice, 관리 단위당 가격 = unitPrice ÷ unitsPerOrder (소수 넷째 자리 HALF_UP),
 * 총액 = 줄 금액 합 + 배송비 합 (🚨 가정: 배송비는 줄마다 한 번).
 * 계획 값이 조회 결과와 다르면 PRODUCT_MISMATCH 가 함께 나오므로 계산 값은 그대로 믿지 않는다.
 */
final class PurchasePlanValidator {

    static final int PRICE_SCALE = 4;

    private PurchasePlanValidator() {
    }

    /**
     * @param supplierId      작업의 거래처
     * @param items           작업 품목의 맥락 (itemId → 맥락 품목)
     * @param lastUnitPrices  같은 거래처 · 같은 품목 마지막 발주의 관리 단위당 단가 (없으면 빠진다)
     * @param checks          이 작업에서 처리한 상품 조회 기록 (상품 코드 → 마지막 결과, 없으면 null)
     */
    record Inputs(Long supplierId, Map<Long, PurchaseContextResponse.Item> items, Map<Long, BigDecimal> lastUnitPrices,
                  Function<String, PurchaseProductCheck> checks) {}

    static PurchaseValidateResponse validate(Inputs in, PurchasePlanRequest plan) {
        List<PurchaseValidateResponse.Issue> issues = new ArrayList<>();
        if (!in.supplierId().equals(plan.supplierId())) {
            issues.add(issue(PurchasePlanIssueCode.SUPPLIER_MISMATCH, null, "이 작업의 거래처가 아니에요"));
        }
        Set<Long> seen = new HashSet<>();
        Map<List<String>, String> products = new HashMap<>();   // [상품 코드, 옵션] → 먼저 고른 품목 이름
        List<PurchaseValidateResponse.LineCalc> calcs = new ArrayList<>();
        BigDecimal lineSum = BigDecimal.ZERO;
        BigDecimal shippingSum = BigDecimal.ZERO;
        for (PurchasePlanRequest.Line line : plan.items()) {
            BigDecimal lineAmount = line.unitPrice().multiply(BigDecimal.valueOf(line.qty()));
            BigDecimal pricePerUnit = perUnit(line.unitPrice(), line.unitsPerOrder());
            calcs.add(new PurchaseValidateResponse.LineCalc(line.itemId(), plain(lineAmount), plain(pricePerUnit)));
            lineSum = lineSum.add(lineAmount);
            shippingSum = shippingSum.add(line.shippingFee());

            PurchaseContextResponse.Item item = in.items().get(line.itemId());
            if (item == null || !seen.add(line.itemId())) {
                issues.add(issue(PurchasePlanIssueCode.ITEM_NOT_IN_JOB, line.itemId(),
                        item == null ? "이 발주 추천에 없는 품목이에요" : item.name() + "을(를) 두 번 넣었어요"));
                continue;
            }
            // 한 주문에 같은 상품 · 옵션은 한 줄만 (실행기 PLACE_ORDER 계약). 둘째 줄에 붙인다
            String first = products.putIfAbsent(Arrays.asList(line.productRef(), line.optionId()), item.name());
            if (first != null) {
                issues.add(issue(PurchasePlanIssueCode.DUPLICATE_PRODUCT, line.itemId(),
                        item.name() + "의 상품(" + line.productRef() + ")은 " + first + "에서 이미 골랐어요"));
            }
            checkLine(in, item, line, pricePerUnit, issues);
        }
        var calculated = new PurchaseValidateResponse.Calculated(calcs, plain(shippingSum), plain(lineSum.add(shippingSum)));
        return new PurchaseValidateResponse(issues.isEmpty(), List.copyOf(issues), calculated);
    }

    private static void checkLine(Inputs in, PurchaseContextResponse.Item item, PurchasePlanRequest.Line line,
                                  BigDecimal pricePerUnit, List<PurchaseValidateResponse.Issue> issues) {
        Long itemId = item.itemId();
        String name = item.name();
        String unit = unitLabel(item.unit());
        InventoryPurchaseConfig config = item.purchaseConfig();

        // 1. 상품 = 이 작업에서 조회한 결과 그대로
        PurchaseProductCheck check = in.checks().apply(line.productRef());
        if (check == null) {
            issues.add(issue(PurchasePlanIssueCode.PRODUCT_MISMATCH, itemId, name + "의 상품(" + line.productRef() + ")을 조회한 적이 없어요"));
        } else if (!check.orderable()) {
            issues.add(issue(PurchasePlanIssueCode.PRODUCT_MISMATCH, itemId, name + "의 상품(" + line.productRef() + ")은 지금 주문할 수 없어요"));
        } else {
            checkSameAsLookup(item, line, check.product(), check, issues);
        }

        // 2. 수량 = ⌈필요량 ÷ 상품 1개의 양⌉
        BigDecimal need = item.needQty();
        if (need == null || need.signum() <= 0) {
            issues.add(issue(PurchasePlanIssueCode.NO_NEED, itemId, name + "은(는) 지금 더 살 필요가 없어요"));
        } else {
            BigDecimal expected = need.divide(line.unitsPerOrder(), 0, RoundingMode.CEILING);
            if (BigDecimal.valueOf(line.qty()).compareTo(expected) != 0) {
                issues.add(issue(PurchasePlanIssueCode.QTY_MISMATCH, itemId,
                        name + "은(는) " + num(expected) + "개를 주문해야 필요량(" + num(need) + unit + ")을 채워요"));
            }
        }

        // 3. 가격 기준 (관리 단위당 최대 가격 · 같은 거래처 마지막 발주 대비 상승률)
        priceProblem(config, in.lastUnitPrices().get(itemId), pricePerUnit, name, unit)
                .ifPresent(message -> issues.add(issue(PurchasePlanIssueCode.PRICE_LIMIT_EXCEEDED, itemId, message)));

        // 4. 도착일
        LocalDate neededBy = item.neededBy();
        if (neededBy != null && line.expectedArrival().isAfter(neededBy)) {
            issues.add(issue(PurchasePlanIssueCode.ARRIVAL_TOO_LATE, itemId,
                    name + "은(는) " + line.expectedArrival() + "에 와서 필요한 날(" + neededBy + ")보다 늦어요"));
        }

        // 5. 지정 상품 · 대안
        checkDesignated(in, item, line, issues);
    }

    /** 계획 줄의 상품 값이 조회 결과와 같은지. 포장을 관리 단위로 못 바꾸면 PACK_UNIT_UNKNOWN */
    private static void checkSameAsLookup(PurchaseContextResponse.Item item, PurchasePlanRequest.Line line,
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
            issues.add(issue(PurchasePlanIssueCode.PACK_UNIT_UNKNOWN, item.itemId(), item.name() + "의 상품 포장 단위("
                    + product.packUnit() + ")를 " + unitLabel(item.unit()) + " 로 바꿀 수 없어요"));
        } else if (units.get().compareTo(line.unitsPerOrder()) != 0) {
            diffs.add("포장 수량");
        }
        if (!diffs.isEmpty()) {
            issues.add(issue(PurchasePlanIssueCode.PRODUCT_MISMATCH, item.itemId(),
                    item.name() + "의 " + String.join(" · ", diffs) + "이(가) 조회한 상품과 달라요"));
        }
    }

    /** 지정 상품을 썼는지, 아니면 대안 사유가 이 작업의 지정 상품 조회 기록으로 확인되는지 · 대체 허용 조건에 맞는지 */
    private static void checkDesignated(Inputs in, PurchaseContextResponse.Item item, PurchasePlanRequest.Line line,
                                        List<PurchaseValidateResponse.Issue> issues) {
        Long itemId = item.itemId();
        String name = item.name();
        InventoryPurchaseConfig config = item.purchaseConfig();
        String designated = config == null ? null : config.productRef();
        boolean hasDesignated = config != null && (config.productRef() != null || config.productUrl() != null);
        PurchasePlanRequest.Alternative alternative = line.alternative();

        if (alternative == null) {
            if (designated == null) {
                issues.add(unconfirmed(itemId, name + "은(는) 지정 상품 코드가 없어 대안 사유(" + PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT + ")를 적어야 해요"));
            } else if (!designated.equals(line.productRef())) {
                issues.add(unconfirmed(itemId, name + "의 지정 상품(" + designated + ")이 아니에요. 대안이면 사유를 적어야 해요"));
            } else if (config.optionId() != null && !config.optionId().equals(line.optionId())) {
                issues.add(unconfirmed(itemId, name + "의 지정 옵션(" + config.optionId() + ")과 달라요"));
            }
            return;
        }

        if (alternative.reason() == PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT) {
            if (hasDesignated || alternative.designatedProductRef() != null) {
                issues.add(unconfirmed(itemId, name + "은(는) 지정 상품이 있어요. 지정 상품부터 확인해야 해요"));
                return;
            }
        } else {
            if (designated == null || !designated.equals(alternative.designatedProductRef())) {
                issues.add(unconfirmed(itemId, name + "의 지정 상품이 " + (designated == null ? "없어요" : designated + " 이에요")));
                return;
            }
            if (designated.equals(line.productRef())) {
                issues.add(unconfirmed(itemId, name + "은(는) 지정 상품을 골랐는데 대안 사유가 적혀 있어요"));
                return;
            }
            Optional<String> why = confirmReason(in, item, alternative.reason(), in.checks().apply(designated));
            if (why.isPresent()) {
                issues.add(unconfirmed(itemId, why.get()));
                return;
            }
        }
        substituteProblem(config, line.productName(), name)
                .ifPresent(message -> issues.add(issue(PurchasePlanIssueCode.SUBSTITUTE_NOT_ALLOWED, itemId, message)));
    }

    /** 대안 사유가 지정 상품 조회 기록으로 확인되지 않으면 그 이유. 확인되면 빈 값 */
    private static Optional<String> confirmReason(Inputs in, PurchaseContextResponse.Item item, PurchaseAlternativeReason reason,
                                                  PurchaseProductCheck designated) {
        String name = item.name();
        if (designated == null) {
            return Optional.of(name + "의 지정 상품을 이 추천에서 조회한 적이 없어요");
        }
        boolean confirmed = switch (reason) {
            case OUT_OF_STOCK -> designated.outOfStock();
            case PRODUCT_NOT_FOUND -> designated.notFound();
            case PRICE_LIMIT_EXCEEDED -> designated.orderable() && designated.product().price() != null && unitsPerPack(item.unit(), designated.product().packQty(), designated.product().packUnit())
                    .flatMap(units -> priceProblem(item.purchaseConfig(), in.lastUnitPrices().get(item.itemId()),
                            perUnit(BigDecimal.valueOf(designated.product().price()), units), name, unitLabel(item.unit())))
                    .isPresent();
            case ARRIVAL_TOO_LATE -> designated.orderable() && item.neededBy() != null
                    && designated.product().expectedDeliveryDate() != null
                    && designated.product().expectedDeliveryDate().isAfter(item.neededBy());
            case NO_DESIGNATED_PRODUCT -> false;   // 앞에서 따로 본다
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

    private static PurchaseValidateResponse.Issue unconfirmed(Long itemId, String message) {
        return issue(PurchasePlanIssueCode.ALTERNATIVE_UNCONFIRMED, itemId, message);
    }

    private static PurchaseValidateResponse.Issue issue(PurchasePlanIssueCode code, Long itemId, String message) {
        return new PurchaseValidateResponse.Issue(code, itemId, message);
    }
}
