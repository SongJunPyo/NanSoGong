package com.nansogong.dto;

import java.time.Instant;

/**
 * 새로 발급한 토스 POS 플러그인 키 (#393). 키 원문은 이 응답에만 한 번 나오고 서버에 남지 않는다.
 * 사장님이 POS 의 난소공 플러그인 설정 탭에 넣는다
 *
 * @param pluginKey 플러그인 설정에 넣을 키 (nsg_ 로 시작)
 */
public record IntegrationPluginKeyResponse(Long integrationId, String pluginKey, Instant issuedAt) {
}
