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
