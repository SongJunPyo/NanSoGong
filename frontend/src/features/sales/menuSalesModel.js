import { recentRange } from '../menu/menuModel.js'
import { won } from '../../lib/format.js'

export const MENU_SALES_PERIODS = [
  { value: 'day', label: '일', days: 1 },
  { value: 'week', label: '주', days: 7 },
  { value: 'month', label: '월', days: 28 },
]

/** 메뉴 분석 화면과 같은 한국 날짜·어제까지의 기간을 사용한다. 월은 최근 28일이다. */
export function menuSalesRange(period, now = new Date()) {
  return recentRange(MENU_SALES_PERIODS.find((item) => item.value === period)?.days ?? 7, now)
}

export const menuSalesQuantity = (quantity) => quantity == null ? '확인 불가' : `${won(quantity)}개`

/** 빈 순위와 판매 미수신·실제 0·비교 대상 없음을 구분한다. 순위 자체는 서버 결과를 사용한다. */
export function menuSalesEmptyMessage(data, kind) {
  if (!data.received || !data.previousReceived) return '판매 자료가 부족해 인기·부진 메뉴를 판단할 수 없어요.'
  if (!data.menus.length) return '분석할 메뉴가 없어요. 메뉴 등록과 POS 메뉴 연결을 확인해 주세요.'
  if (!data.menus.some((row) => row.eligible)) return '판단 가능한 메뉴가 없어요. 아래에서 판단 제외 사유를 확인해 주세요.'
  if (kind === 'popular') return '분석 기간에 판매된 인기 대상 메뉴가 없어요.'
  return '비교 가능한 메뉴 중 판매가 줄어든 메뉴가 없어요.'
}
