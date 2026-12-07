import { useQuery } from '@tanstack/react-query'
import * as api from '@/api/weekly-analysis'
import { useStoreScope } from '@/hooks/useStoreScope'
import { weeklyAnalysisQueryOptions } from './weekly-analysis-queries'

export function useWeeklyAnalysis() {
  return useQuery(weeklyAnalysisQueryOptions(api, useStoreScope()))
}
