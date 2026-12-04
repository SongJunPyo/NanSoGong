export const FUNDS_INPUT = { days: 7, openingBalance: null, operatingMinimum: 0, reservePercentage: null, depositDelayDays: null, receiptPercentage: null, expenseDates: [], additionalExpenses: [] }
const FINANCE_BUTTON_BASE = 'inline-flex min-h-11 cursor-pointer items-center justify-center gap-1.5 rounded-xl px-3 text-caption font-bold transition focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.98] disabled:cursor-not-allowed disabled:opacity-40'
export const FINANCE_ACTION = `${FINANCE_BUTTON_BASE} text-woori-deep hover:bg-woori-tint`
export const FINANCE_PRIMARY = `${FINANCE_BUTTON_BASE} bg-woori-deep text-white hover:bg-woori-blue`
export const FINANCE_INPUT = 'min-h-11 w-full min-w-0 rounded-xl border border-line bg-white px-3 text-label text-ink outline-offset-2 focus-visible:outline-2 focus-visible:outline-woori-blue'
export const EXPENSE_LABELS = { RENT: '월세', PAYROLL: '인건비', UTILITY: '공과금', FEE: '수수료', OTHER: '기타 지출', PLANNED: '직접 입력한 예정' }
export const FUNDING_LINKS = [
  { label: '소상공인 정책자금', description: '소상공인시장진흥공단의 접수 중인 자금과 신청 조건을 확인해요.', url: 'https://ols.semas.or.kr/', purpose: 'OPERATING' },
  { label: '지역신용보증재단 보증 상담', description: '사업장 지역의 보증 제도와 상담 창구를 찾아봐요.', url: 'https://www.koreg.or.kr/', purpose: 'OPERATING' },
  { label: '우리은행 사업자 대출', description: '운영·인테리어·대환 등 사용 목적에 맞는 상품을 확인해요.', url: 'https://smbiz.wooribank.com/nsb/woori?withyou=NBPRD0007', purpose: 'ALL' },
]

export function monthSalesIncomplete(data) {
  const expectedDays = Number(data?.asOfDate?.slice(8, 10))
  return Number.isInteger(expectedDays) && expectedDays > 0
    && (data.monthSales == null || !Number.isInteger(data.receivedSalesDays) || data.receivedSalesDays < expectedDays)
}

export function parkingNotice(data) {
  if (!data) return '조회 후 확인'
  if (data.projection.status === 'NEEDS_BALANCE') return '현재 잔액을 입력해 주세요'
  if (monthSalesIncomplete(data)) return '이번 달 매출 자료 확인이 필요해요'
  if (data.reserveAmount == null) return '예비 자금 비율을 정해 주세요'
  if (data.undatedExpenses > 0) return '지출 결제일 확인이 필요해요'
  if (data.projection.status === 'FORECAST_INCOMPLETE') return '매출 예측 확인이 필요해요'
  return '비용 확인을 완료해 주세요'
}

/** 입력하지 않은 잔액을 0원으로 채우지 않는다. */
export function fundsNumber(value, { optional = false, negative = false } = {}) {
  if (value == null || String(value).trim() === '') {
    if (optional) return null
    throw new Error('금액과 비율을 입력해 주세요.')
  }
  const text = String(value).replaceAll(',', '').trim()
  if (!/^-?\d+(\.\d{1,2})?$/.test(text)) throw new Error('숫자는 소수 둘째 자리까지 입력해 주세요.')
  const number = Number(text)
  if (!Number.isFinite(number) || Math.abs(number) > Number.MAX_SAFE_INTEGER / 100 || (!negative && number < 0)) throw new Error('입력한 금액과 비율을 확인해 주세요.')
  return number
}
