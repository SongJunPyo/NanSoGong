export const weeklyAnalysisKey = ({ memberId, epoch, storeId }) => ['sales', 'weekly-analysis', memberId, epoch, storeId]
export const analysisSettingsKey = ({ memberId, epoch, storeId }) => ['sales', 'analysis-settings', memberId, epoch, storeId]

export function weeklyAnalysisQueryOptions(api, scope) {
  return {
    queryKey: weeklyAnalysisKey(scope),
    queryFn: ({ signal }) => api.getWeeklyAnalysis(scope.storeId, { signal }),
    enabled: Boolean(scope.memberId && scope.storeId),
    retry: false,
    staleTime: 10 * 60_000,
    refetchInterval: (query) => query.state.status === 'success' && query.state.data?.status === 'RUNNING' ? 2_000 : 10 * 60_000,
  }
}

export const ANALYSIS_CATEGORIES = [
  ['SALES_TREND', '매출 추이'], ['COST_LABOR', '비용·인건비'], ['PROMOTION', '프로모션'],
  ['PURCHASE_INVENTORY', '발주·재고'], ['CASH_FLOW', '자금 흐름'],
]

export const WEEKLY_STATUS = {
  SCHEDULED: '월요일 오전 9시부터 지난주 매출을 분석해요.',
  WAITING_FOR_DATA: '지난주 판매 수집이 끝나면 분석을 시작해요.',
  PENDING: '주간 분석을 준비하고 있어요.', RUNNING: '지난주 매출을 분석하고 있어요.',
  FAILED: '이번 주 분석을 완료하지 못했어요.', INSUFFICIENT_DATA: '지난주 판매 자료가 없어 분석을 건너뛰었어요.',
  NOT_CONNECTED: 'POS 연결을 확인하면 주간 분석을 받을 수 있어요.', SUCCESS: '지난주 매출 분석이 도착했어요.',
}
