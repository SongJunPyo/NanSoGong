package com.nansogong.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;

/** 매장·월·분류의 사용자 확인. 행 없음도 UNCONFIRMED이며 비용 자체의 0원과 구분한다. */
@Entity
@Table(name = "expense_confirmation")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ExpenseConfirmation {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "expense_confirmation_id") private Long id;
    @Column(nullable = false) private Long storeId;
    @Column(nullable = false) private LocalDate month;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 30) private ExpenseCategory category;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20) private ExpenseConfirmationStatus status;
    private Long confirmedBy;
    private Instant confirmedAt;

    public static ExpenseConfirmation create(Long storeId, LocalDate month, ExpenseCategory category) {
        ExpenseConfirmation result = new ExpenseConfirmation();
        result.storeId = storeId;
        result.month = month;
        result.category = category;
        result.status = ExpenseConfirmationStatus.UNCONFIRMED;
        return result;
    }

    public void confirm(ExpenseConfirmationStatus status, Long memberId) {
        this.status = status;
        this.confirmedBy = status == ExpenseConfirmationStatus.UNCONFIRMED ? null : memberId;
        this.confirmedAt = status == ExpenseConfirmationStatus.UNCONFIRMED ? null : Instant.now();
    }
}
