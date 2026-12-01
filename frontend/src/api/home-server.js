/** 홈 조회 전용 HTTP 계약. 실패를 예시 데이터나 빈 성공으로 대체하지 않는다. */
export function createHomeApi(request) {
  const path = (storeId) => {
    if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
    return `/stores/${encodeURIComponent(storeId)}/home`
  }
  return {
    getHomeOverview: (storeId, { signal } = {}) => request(path(storeId), { signal }),
    getHomeBriefing: (storeId, { inventoryPage = 0, inventorySize = 5, receivingPage = 0, receivingSize = 5, signal } = {}) =>
      request(`${path(storeId)}/briefing?${new URLSearchParams({ inventoryPage, inventorySize, receivingPage, receivingSize })}`, { signal }),
    getHomeCalendar: (storeId, { year, month, radiusMeters = 3000, page = 0, size = 100, signal } = {}) =>
      request(`${path(storeId)}/calendar?${new URLSearchParams({ year, month, radiusMeters, page, size })}`, { signal }),
  }
}
