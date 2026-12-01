package com.nansogong.model;

/**
 * 거래 시각의 원본 정밀도 (bank_transaction.txn_time_precision).
 * DATE 면 날짜만 받은 거래라 txn_at 은 한국 시간 그날 00:00:00 이다 (실제 거래 시각이 아님). TIME 이면 시각까지 받았다.
 */
public enum BankTransactionTimePrecision {
    DATE, TIME
}
