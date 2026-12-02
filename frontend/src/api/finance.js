import { financeCalendar, financePreview } from './finance-mock.js'

/** 화면 검토용 로컬 예시. 금융 서버·금융사 API를 호출하지 않는다. */
export async function getFinancePreview(days = 7) {
  if (![7, 30].includes(days)) throw new RangeError('예시 기간은 7일 또는 30일을 선택해 주세요.')
  return financePreview(days)
}

export async function getFinanceCalendar(month) {
  if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(month) || month < '1900-01' || month > '2100-12') {
    throw new RangeError('1900년부터 2100년 사이의 올바른 월을 선택해 주세요.')
  }
  return financeCalendar(month)
}
