import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useAuthStore } from '@/store/useAuthStore'
import * as salesApi from '@/api/sales'
import { cashflowQueryOptions, cashflowTransactionsQueryOptions } from './cashflow-queries'
import { salesAnalysisJobQueryOptions, salesAnalysisQueryOptions, salesCalendarExpensesQueryOptions, salesCalendarQueryOptions, salesDayQueryOptions, salesForecastQueryOptions, salesProfitQueryOptions, salesSummaryQueryOptions } from './sales-queries'
import { ANALYSIS_JOB_FINISHED, ANALYSIS_JOB_WAIT_MS, ANALYSIS_PENDING_WAIT_MS } from './salesAnalysisModel'
import * as mock from './mock'
import { expenseBanksQueryOptions, expenseConfirmationsQueryOptions, expenseDetailQueryOptions, expenseDuplicatesQueryOptions, expenseListQueryOptions, expenseMutationOptions, sameExpenseScope } from './expense-queries'
import { useStoreScope } from '@/hooks/useStoreScope'
import { aiJobScope, SALES_SHEET_PERIOD_KEYS, useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'

// TODO 서버 API가 생기면 queryFn 을 api.js 함수로 바꾼다 (화면 코드는 그대로)
//   예) queryFn: () => getInventory(storeId)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
const useMockQuery = (key, data) => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: [...key, storeId], queryFn: async () => data, initialData: data })
}

export const useSalesByDay = () => useMockQuery(['sales', 'salesByDay'], mock.salesByDay)
function useCashflowScope() {
  const { memberId, epoch: sessionEpoch, storeId } = useStoreScope()
  return { memberId, sessionEpoch, storeId }
}

export function useCashflow(range) {
  return useQuery(cashflowQueryOptions(salesApi, useCashflowScope(), range))
}

export function useCashTransactions(date, page, enabled) {
  return useQuery(cashflowTransactionsQueryOptions(salesApi, useCashflowScope(), date, page, enabled))
}

export function useSalesPeriod(params, enabled = true) {
  const options = salesSummaryQueryOptions(salesApi, useCashflowScope(), params)
  return useQuery({ ...options, enabled: options.enabled && enabled })
}

export function useSalesCalendar(month) {
  return useQuery(salesCalendarQueryOptions(salesApi, useCashflowScope(), month))
}

export function useSalesCalendarExpenses(month) {
  return useQuery(salesCalendarExpensesQueryOptions(salesApi, useCashflowScope(), month))
}

export function useSalesDay(date) {
  return useQuery(salesDayQueryOptions(salesApi, useCashflowScope(), date))
}

export function useSalesProfit(range) {
  return useQuery(salesProfitQueryOptions(salesApi, useCashflowScope(), range))
}

export function useSalesForecast(range) {
  return useQuery(salesForecastQueryOptions(salesApi, useCashflowScope(), range))
}

/**
 * 매출 AI 원인 분석 · 운영 제안 (#215). 결과를 읽고, 시작한 작업(또는 다시 들어왔을 때의 진행 중 작업)을 2초마다 조회한다.
 * 작업이 끝나는 순간 한 번만 결과를 다시 읽는다. 기간이 바뀌면 지켜보던 작업을 놓는다 (다른 기간 결과와 섞지 않는다)
 */
export function useSalesAnalysis(period, enabled = true) {
  const scope = useCashflowScope()
  const client = useQueryClient()
  const analysisOptions = salesAnalysisQueryOptions(salesApi, scope, period)
  const analysis = useQuery({ ...analysisOptions, enabled: analysisOptions.enabled && enabled })
  const periodKey = analysisOptions.queryKey.join('|')
  const [watched, setWatched] = useState({ periodKey, jobId: null })
  const watchedJobId = watched.periodKey === periodKey ? watched.jobId : null
  // 다시 들어왔을 때 서버가 준 진행 중 작업도 지켜보는 작업으로 기억한다. 끝난 뒤 결과를 다시 읽으면 runningJob 이 비어
  // 실패 문구가 사라지기 때문이다 (렌더 중 조건부 갱신: 같은 작업이면 다시 부르지 않는다)
  const runningJobId = analysis.data?.runningJob?.jobId ?? null
  if (!watchedJobId && runningJobId) setWatched({ periodKey, jobId: runningJobId })
  const jobId = watchedJobId ?? runningJobId
  // AI 매출 진단 팝업(stage 가 있는 요청)의 작업은 기기에 남겨 화면을 떠나도 끝나면 AI 도우미가 알린다 (AiJobAlerts)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  const start = useMutation({
    mutationFn: () => salesApi.startSalesAnalysis(scope.storeId, period),
    onSuccess: (job) => {
      setWatched({ periodKey, jobId: job.jobId })
      // 기간도 남겨 알림의 '결과 보러 가기'가 그 기간의 팝업을 연다
      if (period.stage) rememberJob(aiJobScope(scope.memberId, scope.storeId), period.stage === 'ACTIONS' ? 'SALES_ACTIONS' : 'SALES_DIAGNOSIS', job.jobId, Object.fromEntries(SALES_SHEET_PERIOD_KEYS.map((key) => [key, period[key]])))
    },
  })
  // 한 작업을 ANALYSIS_JOB_WAIT_MS 넘게 지켜봐도 끝나지 않으면 조회를 멈춘다. '다시 확인'하면 처음부터 다시 잰다
  const [overdueJobId, setOverdueJobId] = useState(null)
  const [waitRound, setWaitRound] = useState(0)
  const overdue = Boolean(jobId) && overdueJobId === jobId
  const jobOptions = salesAnalysisJobQueryOptions(salesApi, scope, jobId, ANALYSIS_JOB_FINISHED)
  const job = useQuery(overdue ? { ...jobOptions, refetchInterval: false } : jobOptions)
  const jobStatus = job.data?.status ?? (start.data?.jobId === jobId ? start.data.status : analysis.data?.runningJob?.status)
  const jobFinished = ANALYSIS_JOB_FINISHED.includes(jobStatus)
  useEffect(() => {
    if (jobFinished) client.invalidateQueries({ queryKey: analysisOptions.queryKey })
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 끝난 순간 한 번만 (기간 키가 바뀌면 jobId 도 바뀐다)
  }, [jobStatus, jobId])
  useEffect(() => {
    if (!jobId || jobFinished) return undefined
    const timer = setTimeout(() => setOverdueJobId(jobId), jobStatus === 'PENDING' ? ANALYSIS_PENDING_WAIT_MS : ANALYSIS_JOB_WAIT_MS)
    return () => clearTimeout(timer)
  }, [jobId, jobFinished, jobStatus, waitRound])
  return {
    analysis,
    job: jobId ? (job.data ?? (start.data?.jobId === jobId ? start.data : analysis.data?.runningJob)) : null,
    jobError: job.error,
    overdue,
    startError: start.error,
    starting: start.isPending,
    start: () => { if (enabled) { start.reset(); start.mutate() } },
    // 작업 조회 실패 · 시간 초과 뒤 다시 확인. 조회가 성공하면 2초 조회가 다시 이어진다
    recheck: () => { setOverdueJobId(null); setWaitRound((round) => round + 1); job.refetch() },
  }
}

export const useExpenses = (params) => useQuery(expenseListQueryOptions(salesApi, useCashflowScope(), params))
export const useExpense = (id) => useQuery(expenseDetailQueryOptions(salesApi, useCashflowScope(), id))
export const useExpenseConfirmations = (month) => useQuery(expenseConfirmationsQueryOptions(salesApi, useCashflowScope(), month))
export const useExpenseBanks = (params) => useQuery(expenseBanksQueryOptions(salesApi, useCashflowScope(), params))
export const useExpenseDuplicates = (id, page, enabled) => useQuery(expenseDuplicatesQueryOptions(salesApi, useCashflowScope(), id, page, enabled))

export function useExpenseActions() {
  const scope = useCashflowScope()
  const client = useQueryClient()
  const currentScope = () => ({ memberId: useAuthStore.getState().user?.memberId, sessionEpoch: useAuthStore.getState().sessionEpoch, storeId: useStoreSelection.getState().storeId })
  const mutation = useMutation(expenseMutationOptions(salesApi, scope, client, currentScope))
  return { ...mutation, isCurrent: () => sameExpenseScope(scope, currentScope()) }
}
export const useSalesSummary = () => useMockQuery(['sales', 'salesSummary'], mock.salesSummary)
