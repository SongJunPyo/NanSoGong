import { request } from './client.js'
import { createHomeApi } from './home-server.js'
import { createHomeLocalEventsApi } from './home-local.js'

export const {
  getHomeOverview, getHomeBriefing, getHomeCalendar, getHomeCalendarMonth,
  startHomeAnalysis, getHomeAnalysisJob, getHomeSuggestions,
} = createHomeApi(request)
export const { getLocalHomeEvents, addLocalHomeEvent } = createHomeLocalEventsApi()

// 운영을 종료한 프로모션처럼 기간이 줄어든 일정 (매장별 · 일정 id → 새 종료일)
const eventEndOverrides = new Map()

/** 일정 종료일을 앞당긴다 (예: 프로모션 운영 종료) */
export async function endHomeEvent(storeId, eventId, endDate) {
  eventEndOverrides.set(storeId, { ...(eventEndOverrides.get(storeId) ?? {}), [eventId]: endDate })
}
