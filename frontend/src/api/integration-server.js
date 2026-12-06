/**
 * 연동 목록 · 토스 POS 연결 · 해제(UF-03, #351) · 쇼핑몰 연결(#465) · 토스 POS 플러그인 키 발급(#393) · POS 메뉴 연결의 HTTP 계약 (UF-04 5 · 6단계, #155).
 * POS 메뉴 연결은 연동(POS 계정)마다 따로 있다: 주소에 integrationId 가 들어간다 (domain.md POS 메뉴 연결).
 */
export function createIntegrationApi(request) {
  const store = (storeId) => {
    if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
    return `/stores/${encodeURIComponent(storeId)}`
  }
  const mappings = (storeId, integrationId) => `${store(storeId)}/integrations/${encodeURIComponent(integrationId)}/pos-menu-mappings`

  return {
    getIntegrations: (storeId, { provider, signal } = {}) =>
      request(`${store(storeId)}/integrations${provider ? '?' + new URLSearchParams({ provider }) : ''}`, { signal }),
    connectTossPlace: (storeId, merchantId) =>
      request(`${store(storeId)}/integrations/toss-place`, { method: 'POST', body: JSON.stringify({ merchantId }) }),
    disconnectIntegration: (storeId, integrationId) =>
      request(`${store(storeId)}/integrations/${encodeURIComponent(integrationId)}/disconnect`, { method: 'POST' }),
    /** 키 원문은 이 응답에만 한 번 나온다. 다시 발급하면 전 키는 바로 못 쓴다 */
    issuePluginKey: (storeId, integrationId) =>
      request(`${store(storeId)}/integrations/${encodeURIComponent(integrationId)}/plugin-key`, { method: 'POST' }),
    /** 제휴 쇼핑몰 연결 (#465): 쇼핑몰별 상태 · 연결 시작(허락 화면 주소) · 콜백. 끊기는 disconnectIntegration */
    getMallConnections: (storeId, { signal } = {}) => request(`${store(storeId)}/integrations/malls`, { signal }),
    startMallConnect: (storeId, mallKey) =>
      request(`${store(storeId)}/integrations/malls/${encodeURIComponent(mallKey)}/connect-requests`, { method: 'POST' }),
    completeMallConnect: (storeId, mallKey, { state, code }) =>
      request(`${store(storeId)}/integrations/malls/${encodeURIComponent(mallKey)}/connections`, { method: 'POST', body: JSON.stringify({ state, code }) }),
    syncPosMenus: (storeId, integrationId) => request(`${mappings(storeId, integrationId)}/sync`, { method: 'POST' }),
    getPosMenuMappings: (storeId, integrationId, { status = null, page = 0, size = 50, signal } = {}) => {
      const params = new URLSearchParams({ page, size })
      if (status) params.set('status', status)
      return request(`${mappings(storeId, integrationId)}?${params}`, { signal })
    },
    updatePosMenuMapping: (storeId, integrationId, mappingId, { status, menuId = null }) =>
      request(`${mappings(storeId, integrationId)}/${encodeURIComponent(mappingId)}`, { method: 'PUT', body: JSON.stringify({ status, menuId }) }),
  }
}
