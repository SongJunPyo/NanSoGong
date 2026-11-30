import { request } from './client.js'

/**
 * 매장 주소 기준 날씨 예보 (백엔드 GET /api/stores/{storeId}/weather)
 *   카카오로 주소 → 좌표, 기상청 단기예보에서 지금과 가장 가까운 시각(forecastAt)의 예보 하나를 돌려준다
 *   응답: { storeId, source: 'KMA', mock, forecast: { forecastAt, temperatureC, sky, precipitationType, precipitationProbability, … } }
 *   하루 최저 · 내일 · 여러 날 예보는 주지 않는다
 */
export const getStoreWeather = (storeId, { signal } = {}) =>
  request(`/stores/${encodeURIComponent(storeId)}/weather`, { signal })
