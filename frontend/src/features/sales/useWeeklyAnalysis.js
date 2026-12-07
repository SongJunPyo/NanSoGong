import { useQuery } from '@tanstack/react-query'
import * as api from '@/api/weekly-analysis'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { weeklyAnalysisQueryOptions } from './weekly-analysis-queries'

export function useAnalysisScope() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const sessionEpoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return { memberId, sessionEpoch, storeId }
}

export function useWeeklyAnalysis() {
  return useQuery(weeklyAnalysisQueryOptions(api, useAnalysisScope()))
}
