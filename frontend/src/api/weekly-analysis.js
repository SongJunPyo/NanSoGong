import { request } from './client'

const path = (storeId) => {
  if (!storeId) throw new Error('매장을 선택해 주세요')
  return `/stores/${encodeURIComponent(storeId)}/agent/sales-analysis`
}

export const getWeeklyAnalysis = (storeId, { signal } = {}) => request(`${path(storeId)}/weekly`, { signal })
export const getAnalysisSettings = (storeId, { signal } = {}) => request(`${path(storeId)}/settings`, { signal })
export const saveAnalysisSettings = (storeId, settings, { signal } = {}) => request(`${path(storeId)}/settings`, {
  method: 'PUT', body: JSON.stringify(settings), signal,
})
