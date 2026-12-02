import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useAuthStore } from '@/store/useAuthStore'
import * as salesApi from '@/api/sales'
import { cashflowQueryOptions, cashflowTransactionsQueryOptions } from './cashflow-queries'
import { salesCalendarExpensesQueryOptions, salesCalendarQueryOptions, salesDayQueryOptions, salesForecastQueryOptions, salesProfitQueryOptions, salesSummaryQueryOptions } from './sales-queries'
import * as mock from './mock'
import { expenseBanksQueryOptions, expenseConfirmationsQueryOptions, expenseDetailQueryOptions, expenseDuplicatesQueryOptions, expenseListQueryOptions, expenseMutationOptions, sameExpenseScope } from './expense-queries'

// TODO 서버 API가 생기면 queryFn 을 api.js 함수로 바꾼다 (화면 코드는 그대로)
//   예) queryFn: () => getInventory(storeId)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
const useMockQuery = (key, data) => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: [...key, storeId], queryFn: async () => data, initialData: data })
}

export const useSalesByDay = () => useMockQuery(['sales', 'salesByDay'], mock.salesByDay)
function useCashflowScope() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const sessionEpoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return { memberId, sessionEpoch, storeId }
}

export function useCashflow(range) {
  return useQuery(cashflowQueryOptions(salesApi, useCashflowScope(), range))
}

export function useCashTransactions(date, page, enabled) {
  return useQuery(cashflowTransactionsQueryOptions(salesApi, useCashflowScope(), date, page, enabled))
}

export function useSalesPeriod(params) {
  return useQuery(salesSummaryQueryOptions(salesApi, useCashflowScope(), params))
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
export const useCosts = () => useMockQuery(['sales', 'costs'], mock.costs)
export const useSalesSummary = () => useMockQuery(['sales', 'salesSummary'], mock.salesSummary)
export const useMenuSales = () => useMockQuery(['sales', 'menuSales'], mock.menuSales)
export const useSalesAnalytics = () => useMockQuery(['sales', 'analytics'], mock.salesAnalytics)
