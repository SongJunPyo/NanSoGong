/** 홈 조회 전용 HTTP 계약. 실패를 예시 데이터나 빈 성공으로 대체하지 않는다. */
export function createHomeApi(request) {
  const path = (storeId) => {
    if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
    return `/stores/${encodeURIComponent(storeId)}/home`
  }
  const api = {
    getHomeOverview: (storeId, { signal } = {}) => request(path(storeId), { signal }),
    getHomeBriefing: (storeId, { inventoryPage = 0, inventorySize = 5, receivingPage = 0, receivingSize = 5, signal } = {}) =>
      request(`${path(storeId)}/briefing?${new URLSearchParams({ inventoryPage, inventorySize, receivingPage, receivingSize })}`, { signal }),
    getHomeCalendar: (storeId, { year, month, radiusMeters = 1000, page = 0, size = 100, signal } = {}) =>
      request(`${path(storeId)}/calendar?${new URLSearchParams({ year, month, radiusMeters, page, size })}`, { signal }),
  }
  const agent = (storeId) => {
    if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
    return `/stores/${encodeURIComponent(storeId)}/agent`
  }
  // 홈 AI 운영 분석 (#368, contracts/home-analysis/README.md). 시작 응답은 브리핑 aiAnalysis.data 와 같은 모양이다
  const analysisApi = {
    /** 오늘 작업이 없을 때만 서버가 새로 시작한다 (202, 아니면 200). refresh=true 는 진행 중이 아니면 새로 시작(다시 분석) */
    startHomeAnalysis: (storeId, { refresh = false } = {}) =>
      request(`${agent(storeId)}/home-analysis${refresh ? '?refresh=true' : ''}`, { method: 'POST' }),
    getHomeAnalysisJob: (storeId, jobId, { signal } = {}) => {
      if (!jobId) throw new Error('조회할 분석 작업이 없어요.')
      return request(`${agent(storeId)}/jobs/${encodeURIComponent(jobId)}`, { signal })
    },
    /** 결정 전(PENDING · NEEDS_FIX) 발주 · 쿠폰 · 메뉴 제안 한 쪽. 순서는 서버 고정 */
    getHomeSuggestions: (storeId, { page = 0, size = 20, signal } = {}) => {
      const query = new URLSearchParams([['type', 'PURCHASE'], ['type', 'COUPON'], ['type', 'MENU'],
        ['status', 'PENDING'], ['status', 'NEEDS_FIX'], ['page', String(page)], ['size', String(size)]])
      return request(`${agent(storeId)}/suggestions?${query}`, { signal })
    },
  }
  return {
    ...api,
    ...analysisApi,
    // 한 달을 읽는 사용자 동작 한 번에 모든 페이지를 모아 공휴일이 뒷페이지에서 빠지지 않게 한다.
    getHomeCalendarMonth: async (storeId, params = {}) => {
      const first = await api.getHomeCalendar(storeId, { ...params, page: 0, size: 100 })
      const total = first.entries.totalElements
      if (first.entries.totalPages > 100) throw new Error('일정이 너무 많아 한 번에 조회할 수 없어요.')
      const sourceState = (data) => JSON.stringify((data.sources ?? []).map(({ source, available, mock, omittedCount }) => ({ source, available, mock, omittedCount })))
      const content = [...first.entries.content]
      for (let page = 1; page < first.entries.totalPages; page += 1) {
        const next = await api.getHomeCalendar(storeId, { ...params, page, size: 100 })
        if (next.entries.totalElements !== total || next.complete !== first.complete || sourceState(next) !== sourceState(first)) throw new Error('조회 중 일정이 바뀌었어요. 새로고침을 다시 눌러 주세요.')
        content.push(...next.entries.content)
      }
      if (new Set(content.map((event) => event.id)).size !== total || content.length !== total) throw new Error('조회 중 일정이 바뀌었어요. 새로고침을 다시 눌러 주세요.')
      return { ...first, entries: { ...first.entries, content, number: 0, totalPages: total ? 1 : 0, first: true, last: true } }
    },
  }
}
