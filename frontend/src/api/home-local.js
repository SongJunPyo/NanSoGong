/** 기존 직접 등록과 같은 임시 보관이다. DB 저장·수요예측 반영으로 표시하지 않는다. */
export function createHomeLocalEventsApi() {
  const events = new Map()
  let sequence = 0
  const keyOf = ({ memberId, sessionEpoch, storeId }) => {
    if (!memberId || !storeId) throw new Error('로그인 후 매장을 선택해 주세요.')
    return JSON.stringify([memberId, sessionEpoch, storeId])
  }
  return {
    getLocalHomeEvents: async (scope) => (events.get(keyOf(scope)) ?? []).map((event) => ({ ...event })),
    addLocalHomeEvent: async (scope, input) => {
      const key = keyOf(scope)
      const title = input.title?.trim()
      if (!title || title.length > 100) throw new Error('일정 이름을 1~100자로 입력해 주세요.')
      const validDate = (date) => /^\d{4}-\d{2}-\d{2}$/.test(date ?? '') && Number.isFinite(Date.parse(`${date}T00:00:00Z`)) && new Date(`${date}T00:00:00Z`).toISOString().slice(0, 10) === date
      if (!validDate(input.startDate) || !validDate(input.endDate) || input.startDate > input.endDate) throw new Error('일정 시작일과 종료일을 확인해 주세요.')
      const event = { id: `custom:${++sequence}`, type: 'CUSTOM', source: 'LOCAL', mock: false, title,
        kind: input.kind ?? null,
        startDate: input.startDate, endDate: input.endDate,
        description: [input.kind, input.impact, '직접 등록 · 임시 보관'].filter(Boolean).join(' · ') }
      events.set(key, [...(events.get(key) ?? []), event])
      return { ...event }
    },
  }
}
