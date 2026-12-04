package com.nansogong.dto;

import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SalesService.saveOrders 입력: POS 주문 1건. 토스 주문 응답에서 이 모양으로 바꾸는 일은
 * PosOrderClient 가 한다. 값이 말이 안 되면 만들 때 IllegalArgumentException:
 * 수량 0 · 취소가 수량보다 많음 · 100자 초과 · 음수 금액(옵션 가격 제외) · 음수 줄 금액 · DECIMAL(19,2) 초과 · 소수 셋째 자리 이하.
 * 이런 주문은 다시 보내도 DB 에서 매번 실패하므로 saveOrders 에 넘기기 전에 거른다 (#79 리뷰).
 *
 * @param externalOrderId POS 주문번호
 * @param orderType       POS가 주지 않으면 null (저장할 때 UNKNOWN)
 * @param totalAmount     최초 결제액 (할인 반영 후, 환불 전)
 * @param canceledAt      취소 · 환불 시각. 없으면 null
 * @param sourceUpdatedAt POS 쪽 수정 시각. 오래된 재수신을 거를 때 쓴다. 없으면 null
 * @param rawPayload      POS 원본 JSON (주문 단위 그대로)
 */
public record PosOrder(
        String externalOrderId,
        Instant orderedAt,
        SalesOrderType orderType,
        SalesOrderStatus status,
        BigDecimal totalAmount,
        BigDecimal discountAmount,
        Instant canceledAt,
        Instant sourceUpdatedAt,
        Map<String, Object> rawPayload,
        List<Line> items
) {
    public PosOrder {
        require(externalOrderId != null && !externalOrderId.isBlank(), "externalOrderId 가 비어 있습니다");
        Objects.requireNonNull(orderedAt, "orderedAt");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(totalAmount, "totalAmount");
        Objects.requireNonNull(rawPayload, "rawPayload");
        require(items != null && !items.isEmpty(), "주문 항목이 없습니다: " + externalOrderId);
        requireText(externalOrderId, "externalOrderId");
        discountAmount = discountAmount == null ? BigDecimal.ZERO : discountAmount;
        requireMoney(totalAmount, "totalAmount", externalOrderId);
        requireMoney(discountAmount, "discountAmount", externalOrderId);
        items = List.copyOf(items);
    }

    /**
     * POS 주문의 한 줄.
     *
     * @param posMenuCode       POS 메뉴 코드
     * @param menuName          판매 당시 메뉴 이름
     * @param quantity          판매 수량 (1 이상)
     * @param canceledQuantity  누적 취소 수량 (0 ~ quantity). 부분 취소를 줄 단위로 받는다.
     *                          전체 취소면 모든 줄을 quantity 만큼 취소로 넣는다 (주문 status 만 보고 환원하지 않는다)
     * @param unitPrice         메뉴 1개 가격 (옵션 제외)
     * @param discountAmount    이 줄의 할인 금액
     * @param options           옵션들. qty 는 메뉴 1개당 수량
     * @param orderType         이 줄의 주문 유형 (토스는 줄마다 매장 · 포장을 준다). POS 가 줄마다 주지 않으면 null 이고
     *                          주문의 orderType 을 따른다. 재고 차감이 매장 · 포장 전용 레시피 줄을 고를 때 쓴다 (#358 리뷰)
     */
    public record Line(
            String posMenuCode,
            String menuName,
            int quantity,
            int canceledQuantity,
            BigDecimal unitPrice,
            BigDecimal discountAmount,
            List<Option> options,
            SalesOrderType orderType
    ) {
        /** 줄 유형 없이 (주문의 orderType 을 따른다) */
        public Line(String posMenuCode, String menuName, int quantity, int canceledQuantity, BigDecimal unitPrice,
                    BigDecimal discountAmount, List<Option> options) {
            this(posMenuCode, menuName, quantity, canceledQuantity, unitPrice, discountAmount, options, null);
        }

        public Line {
            require(posMenuCode != null && !posMenuCode.isBlank(), "posMenuCode 가 비어 있습니다");
            Objects.requireNonNull(menuName, "menuName");
            Objects.requireNonNull(unitPrice, "unitPrice");
            require(quantity > 0, "판매 수량은 1 이상이어야 합니다: " + posMenuCode);
            require(canceledQuantity >= 0 && canceledQuantity <= quantity, "취소 수량은 0 ~ 판매 수량이어야 합니다: " + posMenuCode);
            requireText(posMenuCode, "posMenuCode");
            requireText(menuName, "menuName");
            discountAmount = discountAmount == null ? BigDecimal.ZERO : discountAmount;
            options = options == null ? List.of() : List.copyOf(options);
            requireMoney(unitPrice, "unitPrice", posMenuCode);
            requireMoney(discountAmount, "discountAmount", posMenuCode);
            // 옵션 가격은 음수도 받는다 (사이즈 다운 −500 등). 대신 줄 금액이 음수가 되면 막는다
            BigDecimal optionPrice = options.stream()
                    .map(o -> o.price().multiply(BigDecimal.valueOf(o.qty())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal amount = unitPrice.add(optionPrice).multiply(BigDecimal.valueOf(quantity)).subtract(discountAmount);
            requireMoney(amount, "줄 금액((단가 + 옵션) × 수량 − 할인)", posMenuCode);
        }
    }

    /**
     * 옵션 하나.
     *
     * @param code  POS 옵션 코드
     * @param name  판매 당시 옵션 이름
     * @param qty   메뉴 1개당 수량 (1 이상)
     * @param price 옵션 1개 가격
     */
    public record Option(String code, String name, int qty, BigDecimal price) {
        public Option {
            require(code != null && !code.isBlank(), "옵션 code 가 비어 있습니다");
            Objects.requireNonNull(price, "price");
            require(qty > 0, "옵션 수량은 1 이상이어야 합니다: " + code);
            requireMoneyScale(price, "옵션 가격", code);   // 음수는 받는다 (사이즈 다운 등)
        }
    }

    /**
     * 저장할 줄 목록 (docs/rules/domain.md 판매 → 재고 차감 2 · 3).
     * ① 한 줄 안에 같은 옵션(코드 · 가격이 같음)이 두 번 오면 하나로 합치고 qty 를 더한다 (샷 + 샷 → 샷 qty 2)
     * ② 같은 메뉴 · 같은 단가 · 같은 옵션 조합(코드 · qty · 가격) · 같은 줄 유형이면 한 줄로 합치고 수량 · 취소 수량 · 할인을 더한다
     * 옵션 순서는 따지지 않는다. 결과는 처음 나온 순서를 지키고, 옵션은 코드 순으로 정렬한다.
     * 단가가 다르면 합치지 않는다: 합치면 amount = (unit_price + option_price) × quantity 가 틀어진다.
     */
    public List<Line> mergedItems() {
        Map<LineKey, Line> merged = new LinkedHashMap<>();
        for (Line line : items) {
            Line normalized = new Line(line.posMenuCode(), line.menuName(), line.quantity(), line.canceledQuantity(),
                    line.unitPrice(), line.discountAmount(), mergeOptions(line.options()), line.orderType());
            merged.merge(LineKey.of(normalized), normalized, (a, b) -> new Line(a.posMenuCode(), a.menuName(),
                    a.quantity() + b.quantity(), a.canceledQuantity() + b.canceledQuantity(),
                    a.unitPrice(), a.discountAmount().add(b.discountAmount()), a.options(), a.orderType()));
        }
        return new ArrayList<>(merged.values());
    }

    /**
     * 코드와 가격이 모두 같은 옵션을 합치고 qty 를 더한다 (이름은 처음 것). 정렬은 코드 → 가격 순.
     * 가격이 다르면 합치지 않는다: [샷 500, 샷 0(무료)] 을 합치면 샷 2개 × 500 으로 금액이 커진다 (#79 리뷰).
     */
    private static List<Option> mergeOptions(List<Option> options) {
        Map<List<Object>, Option> byCodeAndPrice = new LinkedHashMap<>();
        for (Option o : options) {
            byCodeAndPrice.merge(List.of(o.code(), normalize(o.price())), o,
                    (a, b) -> new Option(a.code(), a.name(), a.qty() + b.qty(), a.price()));
        }
        return byCodeAndPrice.values().stream().sorted(OPTION_ORDER).toList();
    }

    /** 옵션 정렬 기준: 코드 → 가격. 같은 코드가 가격별로 여러 개여도 순서가 하나로 정해진다 */
    private static final Comparator<Option> OPTION_ORDER =
            Comparator.comparing(Option::code).thenComparing(Option::price, BigDecimal::compareTo);

    /**
     * 같은 줄인지 판단하는 기준: 메뉴 코드 · 단가 · 옵션 조합(코드 · qty · 가격) · 줄 유형. 옵션 순서는 따지지 않는다.
     * 줄 합치기와, 재수신한 주문의 줄을 저장된 판매 항목에 맞춰 볼 때(SalesService) 함께 쓴다.
     * BigDecimal 은 5000 과 5000.00 을 같게 보도록 정규화한다. 옵션 이름은 기준에 넣지 않는다.
     * 매장 1잔 + 포장 1잔처럼 유형만 다른 줄은 합치지 않는다 (차감할 레시피 줄이 다르다).
     */
    public record LineKey(String posMenuCode, BigDecimal unitPrice, List<List<Object>> options, SalesOrderType orderType) {
        public static LineKey of(Line line) {
            return of(line.posMenuCode(), line.unitPrice(), line.options(), line.orderType());
        }

        public static LineKey of(String posMenuCode, BigDecimal unitPrice, List<Option> options, SalesOrderType orderType) {
            List<List<Object>> normalized = options.stream()
                    .sorted(OPTION_ORDER)
                    .map(o -> List.<Object>of(o.code(), o.qty(), normalize(o.price())))
                    .toList();
            return new LineKey(posMenuCode, normalize(unitPrice), normalized, orderType);
        }

        /** 줄 유형을 뺀 기준. 줄 유형 없이 저장된 항목(이 칸이 생기기 전 판매)에 재수신 줄을 맞출 때 쓴다 */
        public LineKey withoutOrderType() {
            return new LineKey(posMenuCode, unitPrice, options, null);
        }
    }

    /** 금액 비교용 정규화: 5000 과 5000.00 을 같은 값으로 본다 */
    private static BigDecimal normalize(BigDecimal value) {
        return value.stripTrailingZeros();
    }

    /** 표의 VARCHAR(100) 칸 (주문번호 · POS 메뉴 코드 · 메뉴 이름) */
    private static final int MAX_TEXT_LENGTH = 100;
    /** 표의 DECIMAL(19,2) 금액 칸이 담을 수 있는 가장 큰 값 */
    private static final BigDecimal MAX_MONEY = new BigDecimal("99999999999999999.99");
    /** 표의 금액 칸 소수 자릿수 (DECIMAL(19,2)) */
    private static final int MONEY_SCALE = 2;

    /** DB 에 넣으면 매번 실패하는 길이를 미리 막는다 (재시도해도 성공하지 않는 주문) */
    private static void requireText(String value, String field) {
        require(value.length() <= MAX_TEXT_LENGTH, field + " 는 " + MAX_TEXT_LENGTH + "자 이하여야 합니다: " + value.length() + "자");
    }

    /** 금액은 0 이상이고 DECIMAL(19,2) 에 들어가야 한다 */
    private static void requireMoney(BigDecimal value, String field, String where) {
        require(value.signum() >= 0, field + " 는 0 이상이어야 합니다: " + where);
        requireMoneyScale(value, field, where);
    }

    /**
     * DECIMAL(19,2) 에 반올림 없이 그대로 들어가는 값인지 확인한다 (부호는 보지 않는다).
     * 4500.000 · 4500.5 는 통과, 4500.005 는 거부: 저장하면 4500.01 로 바뀌어 재수신한 원래 단가와 같은 줄로 맞지 않는다 (#79 리뷰).
     * 끝의 0 은 자릿수로 세지 않는다 (stripTrailingZeros).
     */
    private static void requireMoneyScale(BigDecimal value, String field, String where) {
        require(value.stripTrailingZeros().scale() <= MONEY_SCALE, field + " 는 소수 둘째 자리까지만 받습니다: " + value + " (" + where + ")");
        require(value.abs().compareTo(MAX_MONEY) <= 0, field + " 자릿수가 너무 큽니다: " + where);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
