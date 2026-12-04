package com.nansogong.dto;

/**
 * 플러그인 키로 확인한 호출자 (#393): 그 키를 발급한 연결된 토스 연동 하나.
 * 요청의 merchantId 가 이 연동의 가맹점 ID 와 같을 때만 그 매장 데이터를 읽고 바꾼다
 *
 * @param merchantId 이 연동의 토스 가맹점 ID (integration.external_store_id)
 */
public record PosPluginCaller(Long storeId, Long integrationId, String merchantId) {

    public PosIntegrationRef ref() {
        return new PosIntegrationRef(storeId, integrationId);
    }
}
