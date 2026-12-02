import { financePreview } from '../features/finance/mock.js'

/** 화면 검토용 로컬 예시. 금융 서버·금융사 API를 호출하지 않는다. */
export async function getFinancePreview(days = 7) {
  if (![7, 30].includes(days)) throw new RangeError('예시 기간은 7일 또는 30일을 선택해 주세요.')
  return financePreview(days)
}
