package com.nansogong.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** 운영 비용. source와 생성 요청 지문은 최초 입력 때 고정하고, 삭제 대신 제외한다. */
@Entity
@Table(name = "expense")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Expense {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "expense_id") private Long id;
    @Column(nullable = false) private Long storeId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 30) private ExpenseCategory category;
    @Column(nullable = false, precision = 19, scale = 2) private BigDecimal amount;
    @Column(nullable = false) private LocalDate periodStart;
    @Column(nullable = false) private LocalDate periodEnd;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 10, updatable = false) private ExpenseSource source;
    private Long bankTransactionId;
    private Long duplicateOfExpenseId;
    private Long replacesExpenseId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20) private ExpenseAllocation allocation;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20) private ExpenseStatus status;
    @Column(length = 255) private String memo;
    @Column(length = 100, updatable = false) private String requestKey;
    @Column(length = 64, updatable = false) private String requestHash;
    @CreationTimestamp @Column(nullable = false, updatable = false) private Instant createdAt;
    @UpdateTimestamp @Column(nullable = false) private Instant updatedAt;

    public static Expense create(Long storeId, ExpenseCategory category, BigDecimal amount, LocalDate start,
                                 LocalDate end, ExpenseAllocation allocation, String memo, ExpenseSource source,
                                 Long bankId, String requestKey, String requestHash) {
        Expense expense = new Expense();
        expense.storeId = storeId;
        expense.source = source;
        expense.bankTransactionId = bankId;
        expense.requestKey = requestKey;
        expense.requestHash = requestHash;
        expense.update(category, amount, start, end, allocation, memo);
        expense.status = ExpenseStatus.APPLIED;
        return expense;
    }

    public void update(ExpenseCategory category, BigDecimal amount, LocalDate start, LocalDate end,
                       ExpenseAllocation allocation, String memo) {
        this.category = category;
        this.amount = amount;
        this.periodStart = start;
        this.periodEnd = end;
        this.allocation = allocation;
        this.memo = memo;
    }

    public void changeStatus(ExpenseStatus status) { this.status = status; }
    public void linkBank(Long bankId) { this.bankTransactionId = bankId; }
    public void releaseBank() { this.bankTransactionId = null; }
    public void mergeInto(Long expenseId) { this.duplicateOfExpenseId = expenseId; this.status = ExpenseStatus.EXCLUDED; }
    public void replace(Long expenseId) { this.replacesExpenseId = expenseId; }
    public void reclassify(ExpenseCategory category) { this.category = category; }
}
