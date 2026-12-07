import { createAgentApi } from './agent-server.js'

/**
 * 알림 HTTP 계약: 결정 전 운영 제안 · 알림 목록 (GET …/agent/suggestions, domain.md AI 작업 · 제안 조회 10).
 * 재고 부족 · 주간 재고 정비 알림(STOCK_ALERT)과 발주 · 쿠폰 · 메뉴 · 데이터 보완 제안이 같은 목록으로 온다. 정렬은 서버 고정 (긴급도 → 표시 순서 → 최근)
 */
export const NOTIFICATION_PAGE_SIZE = 100   // 서버 한 쪽 최대
export const NOTIFICATION_MAX_PAGES = 10    // 한 번에 최대 1,000개까지 모은다

export function createNotificationApi(request) {
  const agentApi = createAgentApi(request)
  const getOpenSuggestions = (storeId, { page = 0, signal } = {}) => {
    const query = new URLSearchParams([['status', 'PENDING'], ['status', 'NEEDS_FIX'], ['page', String(page)], ['size', String(NOTIFICATION_PAGE_SIZE)]])
    return agentApi.getSuggestions(storeId, query, { signal })
  }
  return {
    getOpenSuggestions,
    /**
     * 결정 전 알림을 마지막 쪽까지 모은다. 쪽을 읽는 사이 알림이 바뀌면 같은 번호가 두 번 올 수 있어 한 번만 둔다.
     * complete = 끝까지 읽었는지 (최대 쪽 수에서 멈추면 false → 화면이 읽음 · 지움 정리를 하지 않는다)
     */
    getAllOpenSuggestions: async (storeId, { signal } = {}) => {
      const byId = new Map()
      let page = 0
      let last = false
      while (!last && page < NOTIFICATION_MAX_PAGES) {
        const data = await getOpenSuggestions(storeId, { page, signal })
        for (const suggestion of data?.content ?? []) {
          if (!byId.has(suggestion.suggestionId)) byId.set(suggestion.suggestionId, suggestion)
        }
        last = data?.last ?? page + 1 >= (data?.totalPages ?? 0)
        page += 1
      }
      return { content: [...byId.values()], complete: last }
    },
    /**
     * 재고 부족 · 주간 재고 정비 알림(STOCK_ALERT) 확인 · 반려 (#404, domain.md 재고 부족 알림 3).
     * 결정한 알림은 목록에서 빠지고 같은 부족 구간에서 다시 만들지 않는다. 되돌리는 API 는 없다
     */
    decideStockAlert: (storeId, suggestionId, decision = 'ACKNOWLEDGED') => {
      if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
      return request(
        `/stores/${encodeURIComponent(storeId)}/inventory-items/stock-alerts/${encodeURIComponent(suggestionId)}/decisions`,
        { method: 'POST', body: JSON.stringify({ decision }) },
      )
    },
  }
}
