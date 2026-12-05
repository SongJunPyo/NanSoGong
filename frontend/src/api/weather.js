import { request } from './client.js'

/**
 * 매장 주소 기준 날씨 예보 (백엔드 GET /api/stores/{storeId}/weather)
 *   카카오로 주소 → 좌표, 기상청 단기예보에서 지금과 가장 가까운 시각(forecastAt)의 예보 하나를 돌려준다
 *   응답: { storeId, source: 'KMA', mock, forecast: { forecastAt, temperatureC, sky, precipitationType, precipitationProbability, … } }
 *   기존 단일 예보는 헤더에서, /weekly의 7일 예보는 홈 캘린더·AI 날씨 분석에서 공유한다.
 */
export const getStoreWeather = (storeId, { signal } = {}) =>
  request(`/stores/${encodeURIComponent(storeId)}/weather`, { signal })

export const getStoreWeeklyWeather = (storeId, { signal } = {}) =>
  request(`/stores/${encodeURIComponent(storeId)}/weather/weekly`, { signal })
