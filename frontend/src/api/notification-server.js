/**
 * 알림 HTTP 계약: 결정 전 운영 제안 · 알림 목록 (GET …/agent/suggestions, domain.md AI 작업 · 제안 조회 10).
 * 재고 부족 · 주간 재고 정비 알림(STOCK_ALERT)과 발주 · 쿠폰 · 메뉴 · 데이터 보완 제안이 같은 목록으로 온다. 정렬은 서버 고정 (긴급도 → 표시 순서 → 최근)
 */
export const NOTIFICATION_PAGE_SIZE = 100

export function createNotificationApi(request) {
  return {
    getOpenSuggestions: (storeId, { signal } = {}) => {
      if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
      const query = new URLSearchParams([['status', 'PENDING'], ['status', 'NEEDS_FIX'], ['size', String(NOTIFICATION_PAGE_SIZE)]])
      return request(`/stores/${encodeURIComponent(storeId)}/agent/suggestions?${query}`, { signal })
    },
  }
}
