import { won } from '../../lib/format.js'
import { CASHFLOW_CATEGORIES } from '../../utils/cashflow.js'

/**
 * 원가율 · 비용 구성(구현-5-4) · 예상 이익(구현-5-5) 화면 계산.
 * 서버의 null 은 '확인 불가'라 0원 · 0% 로 바꾸지 않는다 (domain.md 원가율 · 비용 구성 5, 예상 이익 4).
 * 상태 코드의 한글 표시는 여기서만 바꾼다.
 */
const isKnown = (value) => value !== null && value !== undefined

export const EXPENSE_CATEGORY_ORDER = ['RENT', 'PAYROLL', 'FEE', 'UTILITY', 'OTHER']
export const expenseCategoryLabel = (category) => CASHFLOW_CATEGORIES[category] ?? category

/** tone 은 파란 카드 위 흰 바탕 Pill 색 (ui.jsx PILL) */
export const PROFIT_STATUS = {
  CONFIRMED: { label: '모두 확인됨', tone: 'okWhite' },
  EXPENSES_UNCONFIRMED: { label: '입력된 비용 기준', tone: 'deep' },
  UNAVAILABLE: { label: '확인 불가', tone: 'warnWhite' },
}

export const PROFIT_MISSING = {
  SALES_NOT_RECEIVED: '아직 받지 못한 판매 자료가 있어요',
  MATERIAL_COST_UNCONFIRMED: '원가를 알 수 없는 판매가 있어요',
  EXPENSE_UNCONFIRMED: '입력을 확인하지 않은 비용 항목이 있어요',
}

export const COST_MISSING_REASONS = {
  NOT_DEDUCTED: '재고 차감 대기',
  NEEDS_FIX: '메뉴 연결 · 레시피 필요',
  NO_UNIT_COST: '판매 당시 단가 없음',
  CANCEL_PENDING: '취소 반영 대기',
  NO_LEDGER: '재고 기록 없음',
}

export const EXPENSE_ALLOCATION = { EVEN: '기간 균등 배분', ON_DATE: '발생일 반영' }
export const EXPENSE_SOURCE = { MANUAL: '직접 입력', BANK: '금융 연동' }

/** 금액. null 은 '확인 불가', 음수는 '−' 를 붙인다 */
export function formatProfitWon(amount) {
  return isKnown(amount) ? `${won(Math.round(Number(amount)))}원` : '확인 불가'
}

/** 요약도 서버 상태를 보존한다. 재조회 실패 때 남은 이전 금액을 현재 값으로 안내하지 않는다. */
export function profitSummaryText({ data, isPending = false, isError = false }) {
  if (isError) return '예상 이익을 불러오지 못했어요.'
  if (isPending) return '예상 이익을 조회 중이에요.'
  if (!data || !['CONFIRMED', 'EXPENSES_UNCONFIRMED'].includes(data.status) || !isKnown(data.expectedProfit)) return '예상 이익을 확인할 수 없어요.'
  const note = data.status === 'EXPENSES_UNCONFIRMED' ? ' · 입력된 비용 기준' : ''
  return `예상 이익은 ${formatProfitWon(data.expectedProfit)}입니다.${note}`
}

/** 비율(%). null 은 '—', 음수(손실)는 '−' 를 붙여 그대로 보여 준다 */
export function formatProfitPercent(rate) {
  if (!isKnown(rate)) return '—'
  const value = Number(rate)
  return `${value < 0 ? '−' : ''}${Math.abs(value).toFixed(1)}%`
}

/** 이익률이 없을 때 이유 (domain.md 예상 이익: 모두 확인됐을 때만 준다) */
export function profitRateNote(profit) {
  if (!profit || isKnown(profit.profitRate)) return ''
  if (profit.status === 'UNAVAILABLE') return '예상 이익을 확인할 수 없어 이익률도 계산하지 않아요.'
  if (profit.status === 'EXPENSES_UNCONFIRMED') return '확인하지 않은 비용 항목이 있어 이익률은 보여 주지 않아요.'
  return '매출이 없어 이익률을 계산할 수 없어요.'
}

/** 사유별 원가 미확인 판매 항목 수 중 0 보다 큰 것만, 정해진 순서대로 */
export function costMissingItems(missingItems = {}) {
  return Object.keys(COST_MISSING_REASONS)
    .filter((reason) => Number(missingItems[reason] ?? 0) > 0)
    .map((reason) => ({ reason, label: COST_MISSING_REASONS[reason], count: Number(missingItems[reason]) }))
}

/** 조회 기간이 해를 넘는지 (넘으면 달 · 날짜에 연도를 붙여 같은 달이 두 번 보여도 구분되게 한다) */
export const rangeCrossesYear = (range) => Boolean(range && range.from.slice(0, 4) !== range.to.slice(0, 4))

/**
 * 미확인 달 · 분류를 달별로 묶는다 → [{ month: '2026-11', label: '11월', categories: '임대료 · 인건비' }]
 * 조회 기간이 해를 넘으면 label 에 연도를 붙인다 ('2025년 12월').
 */
export function unconfirmedByMonth(unconfirmed = [], range) {
  const withYear = rangeCrossesYear(range)
  const months = new Map()
  for (const { month, category } of unconfirmed) {
    const key = month.slice(0, 7)
    if (!months.has(key)) months.set(key, [])
    months.get(key).push(category)
  }
  return [...months].map(([month, categories]) => ({
    month,
    label: withYear ? `${month.slice(0, 4)}년 ${Number(month.slice(5, 7))}월` : `${Number(month.slice(5, 7))}월`,
    categories: EXPENSE_CATEGORY_ORDER.filter((c) => categories.includes(c)).map(expenseCategoryLabel).join(' · '),
  }))
}

/**
 * 분류별 금액(각각 반올림)의 합이 운영 비용 합계(반올림 전 값을 더한 뒤 한 번 반올림)와 다른지.
 * 다르면 화면에 1원쯤 차이가 날 수 있다고 안내한다. 예상 이익은 운영 비용 합계로 계산한다.
 */
export function categoryRoundingDiffers(profit) {
  if (!profit || !isKnown(profit.operatingCost)) return false
  const sum = profit.categories.reduce((total, c) => total + Number(c.amount ?? 0), 0)
  return sum !== Number(profit.operatingCost)
}

/** 비용 구성 표: 재료 · 포장재 원가 + 운영 비용 5분류 (금액 · 비중 · 입력 확인 여부) */
export function costCompositionRows(costs) {
  if (!costs) return []
  return [
    { key: 'MATERIAL', label: '재료 · 포장재 원가', sub: '판매 기준 추정', amount: costs.material.amount, share: costs.material.share, confirmed: costs.material.amount !== null },
    ...costs.categories.map((c) => ({ key: c.category, label: expenseCategoryLabel(c.category), sub: c.confirmed ? '입력 확인' : '입력 미확인', amount: c.amount, share: c.share, confirmed: c.confirmed })),
  ]
}

/**
 * 반영된 비용 한 건의 설명: '11.1 – 11.30 · 기간 균등 배분 · 직접 입력'
 * 조회 기간이 해를 넘거나 비용 적용 기간이 조회 끝 해와 다른 해에 걸치면 날짜에 연도를 붙인다 ('2025.12.1').
 * formatDate(date, withYear) 는 analytics.formatSalesDate 와 같은 모양이다.
 */
export function expenseLineSub(expense, formatDate, range) {
  const year = range?.to.slice(0, 4)
  const withYear = rangeCrossesYear(range)
    || (year !== undefined && [expense.periodStart, expense.periodEnd].some((date) => date.slice(0, 4) !== year))
  const period = expense.periodStart === expense.periodEnd
    ? formatDate(expense.periodStart, withYear)
    : `${formatDate(expense.periodStart, withYear)} – ${formatDate(expense.periodEnd, withYear)}`
  return [period, EXPENSE_ALLOCATION[expense.allocation] ?? expense.allocation, EXPENSE_SOURCE[expense.source] ?? expense.source]
    .filter(Boolean).join(' · ')
}
