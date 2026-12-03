export const financeGuidanceToday = () => new Date(Date.now() + 9 * 60 * 60 * 1000).toISOString().slice(0, 10)

export function financeGuidanceQueryOptions(api, scope, { days, purpose, prerequisite }, today, enabled = true) {
  return {
    queryKey: ['finance', 'guidance', scope.memberId, scope.sessionEpoch, scope.storeId, days, purpose, prerequisite, today],
    queryFn: async ({ signal }) => {
      const result = await api.getFinanceGuidance(scope.storeId, { days, purpose, prerequisite, signal })
      if (result?.source !== 'DEMO' || result.method !== 'RULES' || result.days !== days || result.purpose !== purpose || result.prerequisite !== prerequisite || !result.asOfDate || !result.projection || !Array.isArray(result.candidates)) throw new Error('금융 안내 자료를 확인할 수 없어요. 다시 조회해 주세요.')
      if (result.asOfDate !== today) throw new Error('금융 안내 기준일이 달라요. 기기의 날짜·시간을 확인하고 다시 조회해 주세요.')
      return result
    },
    enabled: Boolean(enabled && scope.memberId && scope.storeId),
    retry: false, staleTime: 0,
  }
}

/** 서버가 반환한 공식 상품 상세 주소만 허용하며 매장·금액·인증값은 덧붙이지 않는다. */
export function financeProductUrl(candidate) {
  try {
    const url = new URL(candidate.sourceUrl)
    return url.protocol === 'https:' && url.hostname === 'spot.wooribank.com' && !url.username && !url.password && !url.port && url.pathname === '/pot/Dream' && /^P\d{9}$/.test(candidate.productId) && url.searchParams.get('PRD_CD') === candidate.productId ? url.href : null
  } catch { return null }
}
