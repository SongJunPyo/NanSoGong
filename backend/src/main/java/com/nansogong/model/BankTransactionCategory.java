package com.nansogong.model;

/**
 * 입출금 거래 분류 (bank_transaction.category).
 * SETTLEMENT 정산입금 / PAYROLL 인건비 / RENT 임대료 / UTILITY 공과금 / SUPPLIER_PAYMENT 거래처대금 / FEE 수수료 / OTHER 기타 / NEEDS_CHECK 확인필요
 */
public enum BankTransactionCategory {
    SETTLEMENT, PAYROLL, RENT, UTILITY, SUPPLIER_PAYMENT, FEE, OTHER, NEEDS_CHECK
}
