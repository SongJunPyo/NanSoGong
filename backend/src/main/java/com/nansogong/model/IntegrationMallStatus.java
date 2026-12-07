package com.nansogong.model;

/** 제휴 쇼핑몰 연결 상태 (#465, 화면 표시용). 연결 행이 없거나 끊었으면 NOT_CONNECTED, 토큰이 만료 · 사라졌으면 EXPIRED */
public enum IntegrationMallStatus {
    NOT_CONNECTED, CONNECTED, EXPIRED
}
