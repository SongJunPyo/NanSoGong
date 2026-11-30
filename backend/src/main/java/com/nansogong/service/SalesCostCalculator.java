package com.nansogong.service;

import com.nansogong.model.ExpenseAllocation;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.SalesCostMissingReason;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 원가율 · 비용 구성 조회(구현-5-4, #140)의 계산만 모은 곳. DB · 다른 서비스를 부르지 않는다.
 * 기준은 #119 "비용 · 원가 · 예상 이익 구현 기준안" 1(기간 배분) · 2(재료 원가)와 docs/rules/domain.md 원가율 · 비용 구성.
 * 무엇을 나눌지(원가율 = 재료 원가 ÷ 매출)는 SalesCostService 가 정하고, 여기서는 배분 · 합산 · 비율만 한다.
 */
final class SalesCostCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private SalesCostCalculator() {}

    // ------------------------------------------------------------------ 운영 비용 기간 배분 (기준안 1)

    /**
     * 비용 한 건 (ExpenseService.getPeriod 의 ExpenseResponse 에서 필요한 칸만).
     * ON_DATE 는 하루짜리라(periodStart == periodEnd, ExpenseService 가 검증) periodStart 를 발생일로 본다.
     *
     * @param amount 비용 금액 (0 이상)
     */
    record ExpenseLine(ExpenseCategory category, BigDecimal amount, LocalDate periodStart, LocalDate periodEnd,
                       ExpenseAllocation allocation) {
        ExpenseLine {
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(periodStart, "periodStart");
            Objects.requireNonNull(periodEnd, "periodEnd");
            Objects.requireNonNull(allocation, "allocation");
            if (amount.signum() < 0) {
                throw new IllegalArgumentException("비용 금액은 0 이상이어야 합니다: " + amount);
            }
            if (periodEnd.isBefore(periodStart)) {
                throw new IllegalArgumentException("적용 종료일이 시작일보다 빠릅니다: " + periodStart + " ~ " + periodEnd);
            }
        }
    }

    /**
     * 조회 기간(from ~ to, 양 끝 포함)에 들어가는 비용 한 건의 몫. 반올림하지 않은 정확한 값이다.
     * EVEN: 금액 × 겹친 일수 ÷ 전체 적용 일수. ON_DATE: 발생일이 조회 기간 안이면 전액, 아니면 0.
     */
    static Fraction share(ExpenseLine expense, LocalDate from, LocalDate to) {
        checkRange(from, to);
        if (expense.allocation() == ExpenseAllocation.ON_DATE) {
            LocalDate date = expense.periodStart();
            return within(date, from, to) ? Fraction.of(expense.amount()) : Fraction.ZERO;
        }
        long overlap = overlapDays(expense.periodStart(), expense.periodEnd(), from, to);
        if (overlap == 0) {
            return Fraction.ZERO;
        }
        long total = days(expense.periodStart(), expense.periodEnd());
        return new Fraction(expense.amount().multiply(BigDecimal.valueOf(overlap)), BigInteger.valueOf(total));
    }

    /**
     * 분류별 몫의 합 (반올림 전). 5개 분류를 모두 넣는다 (비용이 없는 분류는 0, 분류 순서대로).
     */
    static Map<ExpenseCategory, Fraction> sumByCategory(List<ExpenseLine> expenses, LocalDate from, LocalDate to) {
        Map<ExpenseCategory, Fraction> sums = new EnumMap<>(ExpenseCategory.class);
        for (ExpenseCategory category : ExpenseCategory.values()) {
            sums.put(category, Fraction.ZERO);
        }
        for (ExpenseLine expense : expenses) {
            sums.merge(expense.category(), share(expense, from, to), Fraction::plus);
        }
        return sums;
    }

    /** 반올림 전 값의 합. 합계는 이 값을 {@link Fraction#won()} 으로 한 번만 반올림한다. */
    static Fraction total(Iterable<Fraction> values) {
        Fraction sum = Fraction.ZERO;
        for (Fraction value : values) {
            sum = sum.plus(value);
        }
        return sum;
    }

    // ------------------------------------------------------------------ 재료 원가 · 반영률 (기준안 2)

    /** 판매 항목 하나의 원가 상태. */
    enum CostState {
        /** 재료 원가가 모두 확인됨 */
        CONFIRMED,
        /** 재고를 쓰지 않는 메뉴 (deduct_status SKIPPED). 원가 0, 반영률 대상에서 뺀다 */
        SKIPPED,
        /** 원가를 알 수 없음. 사유는 {@link SalesCostMissingReason} */
        MISSING
    }

    /**
     * 판매 항목 하나 (원래 판매의 영업일로 고른 것).
     *
     * @param netQuantity 남은 판매 수량 = quantity − canceled_quantity. 0 이면 전부 취소라 반영률 대상이 아니다
     * @param cost        CONFIRMED 일 때 취소 환원까지 뺀 재료 원가 (반올림 전). 그 밖에는 null
     * @param reason      MISSING 일 때만
     */
    record SaleItemCost(int netQuantity, CostState state, BigDecimal cost, SalesCostMissingReason reason) {
        SaleItemCost {
            Objects.requireNonNull(state, "state");
            if (netQuantity < 0) {
                throw new IllegalArgumentException("남은 판매 수량은 0 이상이어야 합니다: " + netQuantity);
            }
            if (state == CostState.CONFIRMED && cost == null) {
                throw new IllegalArgumentException("원가가 확인된 항목에는 원가가 있어야 합니다");
            }
            if (state == CostState.MISSING && reason == null) {
                throw new IllegalArgumentException("원가 미확인 항목에는 사유가 있어야 합니다");
            }
        }

        static SaleItemCost confirmed(int netQuantity, BigDecimal cost) {
            return new SaleItemCost(netQuantity, CostState.CONFIRMED, cost, null);
        }

        static SaleItemCost skipped(int netQuantity) {
            return new SaleItemCost(netQuantity, CostState.SKIPPED, null, null);
        }

        static SaleItemCost missing(int netQuantity, SalesCostMissingReason reason) {
            return new SaleItemCost(netQuantity, CostState.MISSING, null, reason);
        }
    }

    /**
     * 재료 원가 집계 결과.
     *
     * @param confirmedCost     원가가 확인된 항목의 재료 원가 합 (반올림 전). 확인된 항목이 없으면 0
     * @param confirmedQuantity 원가가 모두 확인된 남은 판매 수량
     * @param targetQuantity    반영률 대상 남은 판매 수량 (전부 취소 · SKIPPED 제외)
     * @param coverageRate      판매 수량 기준 원가 반영률 (%, 소수 첫째 자리). 대상이 0 이면 null
     * @param complete          대상 판매의 원가가 모두 확인됐는지. 반영률을 반올림한 값으로 판단하지 않는다
     * @param missingItems      사유별 원가 미확인 판매 항목 수 (모든 사유를 0 부터 넣는다)
     */
    record MaterialCost(BigDecimal confirmedCost, long confirmedQuantity, long targetQuantity, BigDecimal coverageRate,
                        boolean complete, Map<SalesCostMissingReason, Long> missingItems) {}

    static MaterialCost materialCost(List<SaleItemCost> items) {
        BigDecimal cost = BigDecimal.ZERO;
        long confirmed = 0;
        long target = 0;
        Map<SalesCostMissingReason, Long> missing = new EnumMap<>(SalesCostMissingReason.class);
        for (SalesCostMissingReason reason : SalesCostMissingReason.values()) {
            missing.put(reason, 0L);
        }
        for (SaleItemCost item : items) {
            if (item.netQuantity() == 0 || item.state() == CostState.SKIPPED) {
                continue;
            }
            target += item.netQuantity();
            if (item.state() == CostState.CONFIRMED) {
                confirmed += item.netQuantity();
                cost = cost.add(item.cost());
            } else {
                missing.merge(item.reason(), 1L, Long::sum);
            }
        }
        BigDecimal rate = target == 0 ? null
                : BigDecimal.valueOf(confirmed).multiply(HUNDRED).divide(BigDecimal.valueOf(target), 1, RoundingMode.HALF_UP);
        return new MaterialCost(cost, confirmed, target, rate, confirmed == target, Collections.unmodifiableMap(missing));
    }

    // ------------------------------------------------------------------ 비율

    /**
     * part ÷ whole × 100 (%, 소수 첫째 자리 반올림, 매출 집계 8 의 증감률과 같은 자릿수).
     * 둘 중 하나가 null 이거나 whole 이 0 이하면 null (0 % 로 보여 주지 않는다).
     */
    static BigDecimal percent(BigDecimal part, BigDecimal whole) {
        if (part == null || whole == null || whole.signum() <= 0) {
            return null;
        }
        return part.multiply(HUNDRED).divide(whole, 1, RoundingMode.HALF_UP);
    }

    /** 반올림 전 값끼리의 비율. 분류별 비중은 반올림한 금액이 아니라 이 값으로 구한다. */
    static BigDecimal percent(Fraction part, Fraction whole) {
        if (part == null || whole == null || whole.numerator().signum() <= 0) {
            return null;
        }
        // (pn / pd) ÷ (wn / wd) = pn × wd ÷ (pd × wn)
        BigDecimal numerator = part.numerator().multiply(new BigDecimal(whole.denominator())).multiply(HUNDRED);
        BigDecimal denominator = whole.numerator().multiply(new BigDecimal(part.denominator()));
        return numerator.divide(denominator, 1, RoundingMode.HALF_UP);
    }

    /** 원 단위 반올림 (.5 는 올림) */
    static BigDecimal won(BigDecimal value) {
        return value.setScale(0, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ 날짜

    private static long days(LocalDate start, LocalDate end) {
        return ChronoUnit.DAYS.between(start, end) + 1;
    }

    private static long overlapDays(LocalDate start, LocalDate end, LocalDate from, LocalDate to) {
        LocalDate first = start.isAfter(from) ? start : from;
        LocalDate last = end.isBefore(to) ? end : to;
        return last.isBefore(first) ? 0 : days(first, last);
    }

    private static boolean within(LocalDate date, LocalDate from, LocalDate to) {
        return !date.isBefore(from) && !date.isAfter(to);
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("조회 종료일이 시작일보다 빠릅니다: " + from + " ~ " + to);
        }
    }

    // ------------------------------------------------------------------ 반올림 전 값

    /**
     * 반올림하지 않은 금액 numerator ÷ denominator.
     * 31일처럼 나누어떨어지지 않는 배분을 소수로 자르지 않고 더하려고 분수로 둔다.
     * 원 단위 반올림({@link #won()})은 합계에서 한 번만 한다 (.5 는 올림).
     */
    record Fraction(BigDecimal numerator, BigInteger denominator) {
        static final Fraction ZERO = new Fraction(BigDecimal.ZERO, BigInteger.ONE);

        Fraction {
            Objects.requireNonNull(numerator, "numerator");
            Objects.requireNonNull(denominator, "denominator");
            if (denominator.signum() <= 0) {
                throw new IllegalArgumentException("분모는 양수여야 합니다: " + denominator);
            }
        }

        static Fraction of(BigDecimal value) {
            return new Fraction(value, BigInteger.ONE);
        }

        Fraction plus(Fraction other) {
            if (denominator.equals(other.denominator)) {
                return new Fraction(numerator.add(other.numerator), denominator);
            }
            BigInteger gcd = denominator.gcd(other.denominator);
            BigInteger lcm = denominator.divide(gcd).multiply(other.denominator);
            BigDecimal left = numerator.multiply(new BigDecimal(lcm.divide(denominator)));
            BigDecimal right = other.numerator.multiply(new BigDecimal(lcm.divide(other.denominator)));
            return new Fraction(left.add(right), lcm);
        }

        /** 원 단위 반올림 (.5 는 올림). 나눗셈과 반올림을 한 번에 해서 중간에 자르지 않는다. */
        BigDecimal won() {
            return numerator.divide(new BigDecimal(denominator), 0, RoundingMode.HALF_UP);
        }
    }
}
