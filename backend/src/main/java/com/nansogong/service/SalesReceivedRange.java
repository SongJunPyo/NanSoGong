package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.model.IntegrationStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 입출금 조회 · 매출 조회가 같이 쓰는 "받은 범위" (docs/rules/domain.md 입출금 조회 · 매출 집계).
 * 받은 범위 = 받은 자료의 첫 날짜 ~ 연동의 마지막 동기화 날짜. 그 밖의 날은 0 이 아니라 '받지 못한 날'이다.
 */
final class SalesReceivedRange {

    private SalesReceivedRange() {}

    /**
     * 이 시각까지의 자료를 받았다고 보는 기준.
     * - 연결이 살아 있는(해제하지 않은) 연동이 있으면 그중 가장 이른 마지막 동기화 시각. 하나라도 한 번도 받지 않았으면 null
     * - 모두 해제했으면 마지막으로 받은 시각 (그 뒤로는 받지 않는다)
     * - 연동이 없으면 null
     */
    static Instant syncedUntil(List<IntegrationConnectionResponse> connections) {
        List<IntegrationConnectionResponse> active = connections.stream()
                .filter(c -> c.status() != IntegrationStatus.DISCONNECTED)
                .toList();
        if (!active.isEmpty()) {
            if (active.stream().anyMatch(c -> c.lastSyncedAt() == null)) {
                return null;
            }
            return active.stream().map(IntegrationConnectionResponse::lastSyncedAt).min(Comparator.naturalOrder()).orElseThrow();
        }
        return connections.stream().map(IntegrationConnectionResponse::lastSyncedAt)
                .filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
    }

    /**
     * 그날을 받은 날로 보는지. 자료가 들어온 날은 그대로 받은 날이다 (받은 범위 밖이어도).
     * 자료가 없는 날은 받은 범위(receivedFrom ~ lastReceivedDate) 안이면 받은 날(0), 밖이면 받지 못한 날(null).
     */
    static boolean received(LocalDate date, boolean hasData, LocalDate receivedFrom, LocalDate lastReceivedDate) {
        return hasData || (receivedFrom != null && lastReceivedDate != null
                && !date.isBefore(receivedFrom) && !date.isAfter(lastReceivedDate));
    }
}
