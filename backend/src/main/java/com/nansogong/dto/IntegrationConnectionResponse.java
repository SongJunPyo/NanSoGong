package com.nansogong.dto;

import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;

import java.time.Instant;

/**
 * 연동 하나의 연결 상태. 인증값 · 참조(auth_ref)는 넣지 않는다.
 *
 * @param externalStoreId 외부 서비스의 매장 ID (토스 POS 는 merchantId). 비밀값이 아니라 화면에 보여 준다
 * @param disconnectedAt  해제한 시각. 연결 중이면 null
 * @param lastSyncedAt    마지막으로 데이터를 받은 시각. 한 번도 받지 않았으면 null
 * @param pluginKeyIssuedAt 토스 POS 플러그인 키를 마지막으로 발급한 시각 (#393). 발급하지 않았으면 null. 키 값은 넣지 않는다
 */
public record IntegrationConnectionResponse(
        Long integrationId,
        IntegrationProvider provider,
        IntegrationStatus status,
        String externalStoreId,
        Instant connectedAt,
        Instant disconnectedAt,
        Instant lastSyncedAt,
        Instant pluginKeyIssuedAt
) {
    public static IntegrationConnectionResponse from(Integration integration) {
        return new IntegrationConnectionResponse(integration.getId(), integration.getProvider(), integration.getStatus(),
                integration.getExternalStoreId(), integration.getConnectedAt(), integration.getDisconnectedAt(),
                integration.getLastSyncedAt(), integration.getPluginKeyIssuedAt());
    }
}
