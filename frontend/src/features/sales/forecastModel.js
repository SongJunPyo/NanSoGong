import { todayDateKey } from '../../utils/format.js'

export function forecastDefaultRange(now = new Date()) {
  const today = todayDateKey(now)
  const end = new Date(`${today.slice(0, 7)}-01T00:00:00Z`)
  end.setUTCMonth(end.getUTCMonth() + 1, 0)
  return { from: `${today.slice(0, 7)}-01`, to: end.toISOString().slice(0, 10) }
}

export const FORECAST_STATUS = { COMPLETE: '조회 기간 확보됨', PARTIAL: '일부 자료 미확보', UNAVAILABLE: '예상 판매액 확인 불가' }
const REASONS = {
  GROSS_CURRENT_PRICE_ESTIMATE: '현재 판매가 기준 예상 판매액이며 할인·취소·옵션은 미반영이에요.',
  AGGREGATE_UNCERTAINTY_NOT_AVAILABLE: '매장 매출의 합산 예측 범위는 제공되지 않아요.',
  LATEST_RUN_STATUS_NOT_AVAILABLE: '최신 예측 작업의 성공·실패·자료 부족 원인은 현재 조회로 구분할 수 없어요.',
  ACTUAL_SALES_NOT_FULLY_RECEIVED: '실제 매출을 받지 못한 날이 있어 전체 합계를 확인할 수 없어요.',
  NO_ON_SALE_MENUS: '현재 판매 중인 기본 메뉴가 없어 예상 판매액을 환산할 수 없어요.',
  EARLIER_DATA_INCLUDED: '이전 날짜에 집계한 자료의 예측이 포함돼 있어요. 날짜별 기준 시각을 확인해 주세요.',
  MIXED_DATA_AS_OF: '같은 날짜에 서로 다른 집계 시각의 메뉴 예측이 포함돼 있어요.',
  FORECAST_NOT_FULLY_AVAILABLE: '예측이 없는 메뉴·날짜가 있어 전체 합계는 확인 불가예요. 월말까지 임의로 늘리지 않아요.',
}
export const forecastReasonMessages = (reasons = []) => reasons.map((code) => REASONS[code] ?? '추가 확인이 필요한 예측 자료가 있어요.')
export const forecastValueKnown = (value) => value != null && Number.isFinite(Number(value))

/** 서버가 준 날짜와 금액만 그린다. null을 0으로 채우거나 빈 기간을 연장하지 않는다. */
export function forecastChartRows(model) {
  return [...model.actual.map((day) => ({ ...day, kind: 'actual' })), ...model.forecast.map((day) => ({ ...day, kind: 'forecast' }))]
}

/** 미수신 날짜와 실제/예측 경계에서 선을 끊는다. 한 점도 별도 표시한다. */
export function forecastSegments(points) {
  const segments = []
  let current = []
  for (const point of points) {
    if (!forecastValueKnown(point.amount) || (current.length && current.at(-1).kind !== point.kind)) {
      if (current.length) segments.push(current)
      current = []
    }
    if (forecastValueKnown(point.amount)) current.push(point)
  }
  if (current.length) segments.push(current)
  return segments
}
