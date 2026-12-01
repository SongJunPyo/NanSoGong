import { salesSummaryQueryOptions } from '../sales/sales-queries.js'
import { homeSalesPreviewParams, homeInventoryPreviewAt } from './homeModel.js'

/** 조건이 바뀌면 이전 매장·세션·페이지를 초기 자료로 쓰지 않는다. */
export function homeQueryOptions(api, scope, kind, params = {}) {
  const { memberId, sessionEpoch, storeId } = scope
  const method = { overview: 'getHomeOverview', briefing: 'getHomeBriefing', calendar: 'getHomeCalendar', store: 'getStore' }[kind]
  return {
    queryKey: ['home', kind, memberId, sessionEpoch, storeId, params],
    queryFn: ({ signal }) => api[method](storeId, { ...params, signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
    staleTime: 30_000,
  }
}

/** 달·반경 변경, 포커스/재연결만으로 외부 API를 호출하지 않는다. 새로고침 버튼이 refetch한다. */
export function homeCalendarQueryOptions(api, scope, params) {
  return {
    ...homeQueryOptions({ getHomeCalendar: api.getHomeCalendarMonth }, scope, 'calendar', params),
    enabled: false,
    refetchOnMount: false,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  }
}
export const homeLocalEventsKey = ({ memberId, sessionEpoch, storeId }) => ['home', 'local-events', memberId, sessionEpoch, storeId]

/** 선택한 과거 날짜의 매출만 읽는다. 기존 매출 API의 회원·세션·매장·기간 캐시를 재사용한다. */
export function homeSalesPreviewQueryOptions(api, scope, date, today) {
  const params = homeSalesPreviewParams(date, today)
  return {
    ...salesSummaryQueryOptions(api, scope, params ?? {}),
    enabled: Boolean(scope.memberId && scope.storeId && params && date !== today),
  }
}

export function homeInventoryPreviewQueryOptions(api, scope, date, today, page = 0) {
  const { memberId, sessionEpoch, storeId } = scope
  const at = homeInventoryPreviewAt(date, today)
  return {
    queryKey: ['home', 'inventory-preview', memberId, sessionEpoch, storeId, date, page],
    queryFn: ({ signal }) => api.getHomeInventoryPreview(storeId, { at, page, size: 5, signal }),
    enabled: Boolean(memberId && storeId && at),
    retry: false,
  }
}
