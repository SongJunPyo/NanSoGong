package com.nansogong.model;

/** 외부 실행 진행 (execution.exec_status) */
public enum ExecutionStatus {
    PENDING, RUNNING, WAITING_AUTH, SUCCEEDED, FAILED, PARTIALLY_SUCCEEDED, CHECKING, MANUALLY_CLOSED
}
