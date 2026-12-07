package com.nansogong.dto;

import com.nansogong.model.IntegrationMallStatus;

import java.time.Instant;

/**
 * 제휴 쇼핑몰 하나의 연결 상태 (#465). 토큰 · 저장 위치(auth_ref)는 넣지 않는다.
 *
 * @param baseUrl        사장님 브라우저가 여는 쇼핑몰 주소 (설정 base-url, 끝의 / 없음). 화면이 상품을 찾으러 그 쇼핑몰을 연다. 설정이 비면 null
 * @param integrationId  연결 행 번호. 한 번도 연결하지 않았으면 null (끊은 연결은 번호가 남는다)
 * @param accountRef     쇼핑몰 계정 (로그인 아이디). 연결한 적 없으면 null
 * @param tokenExpiresAt 연결 토큰 만료 시각. 이 시각이 지나면 다시 연결해야 한다
 */
public record IntegrationMallConnectionResponse(
        String mallKey,
        String mallName,
        String baseUrl,
        Long integrationId,
        IntegrationMallStatus status,
        String accountRef,
        Instant connectedAt,
        Instant tokenExpiresAt
) {}
