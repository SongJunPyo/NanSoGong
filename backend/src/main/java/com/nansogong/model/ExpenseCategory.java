package com.nansogong.model;

/** 운영 비용만 포함한다. 원재료 구매 대금은 재고 원가와 별도로 다시 차감하지 않는다. */
public enum ExpenseCategory { RENT, PAYROLL, FEE, UTILITY, OTHER }
