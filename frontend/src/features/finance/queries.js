import { useQuery } from '@tanstack/react-query'
import { useCashflow } from '@/features/sales/queries'
import { financeCalendarRange } from './financeModel'
import { getFinancePreview } from '@/api/finance'
import * as financeApi from '@/api/finance'
import { financeGuidanceQueryOptions } from './guidance-queries'
import { useStoreScope } from '@/hooks/useStoreScope'

function useFinanceScope() {
  const { memberId, epoch: sessionEpoch, storeId } = useStoreScope()
  return { memberId, sessionEpoch, storeId }
}

export function useFinanceGuidance(conditions, today) {
  return useQuery(financeGuidanceQueryOptions(financeApi, useFinanceScope(), conditions, today))
}

export function useFinanceFundsPlan(input, today) {
  const scope = useFinanceScope()
  return useQuery({
    queryKey: ['finance', 'funds-plan', scope.memberId, scope.sessionEpoch, scope.storeId, today, input],
    queryFn: async ({ signal }) => {
      const data = await financeApi.getFinanceFundsPlan(scope.storeId, input, { signal })
      if (data?.source !== 'STORE_RECORDS' || data.asOfDate !== today || data.days !== input.days || !data.settlements || !data.projection || !Array.isArray(data.calendar) || !Array.isArray(data.expenses)) throw new Error('자금 자료의 기준일·내용을 확인할 수 없어요. 다시 조회해 주세요.')
      return data
    },
    enabled: Boolean(scope.memberId && scope.storeId), retry: false, staleTime: 0,
  })
}

export function useFinancePreview(days) {
  const { memberId, epoch, storeId } = useStoreScope()
  return useQuery({
    queryKey: ['finance', 'preview', memberId, epoch, storeId, days],
    queryFn: () => getFinancePreview(days),
    enabled: Boolean(memberId && storeId),
    staleTime: Infinity,
    retry: false,
  })
}

/** 기존 입출금 화면과 같은 서버 API·회원/세션/매장/기간 캐시를 공유한다. */
export function useFinanceCalendar(month) {
  return useCashflow(financeCalendarRange(month))
}
