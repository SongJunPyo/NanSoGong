package com.nansogong.dto;

import java.time.Instant;

/** 쇼핑몰 연결 시작 (#465). 화면은 authorizeUrl 로 이동한다. expiresAt 까지 콜백을 마쳐야 한다 (state 만료) */
public record IntegrationMallConnectStartResponse(String authorizeUrl, Instant expiresAt) {}
