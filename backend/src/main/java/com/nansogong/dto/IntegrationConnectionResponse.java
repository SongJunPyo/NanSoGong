package com.nansogong.dto;

import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;

import java.time.Instant;

/**
 * 연동 하나의 연결 상태. 인증값 · 참조(auth_ref)는 넣지 않는다.
 *
 * @param lastSyncedAt 마지막으로 데이터를 받은 시각. 한 번도 받지 않았으면 null
 */
public record IntegrationConnectionResponse(
        Long integrationId,
        IntegrationProvider provider,
        IntegrationStatus status,
        Instant lastSyncedAt
) {
    public static IntegrationConnectionResponse from(Integration integration) {
        return new IntegrationConnectionResponse(integration.getId(), integration.getProvider(),
                integration.getStatus(), integration.getLastSyncedAt());
    }
}
