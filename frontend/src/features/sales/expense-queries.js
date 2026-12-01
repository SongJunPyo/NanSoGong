const root = ({ memberId, sessionEpoch, storeId }) => ['sales', 'expenses', memberId, sessionEpoch, storeId]
const ready = (scope) => Boolean(scope.memberId && scope.storeId)
export const sameExpenseScope = (a, b) => a.memberId === b.memberId && a.sessionEpoch === b.sessionEpoch && a.storeId === b.storeId

export const expenseListQueryOptions = (api, scope, params) => ({
  queryKey: [...root(scope), 'list', params.from, params.to, params.category ?? '', params.status ?? '', params.page ?? 0],
  queryFn: ({ signal }) => api.getExpenses(scope.storeId, params, { signal }), enabled: ready(scope), retry: false, staleTime: 0,
})
export const expenseDetailQueryOptions = (api, scope, id) => ({
  queryKey: [...root(scope), 'detail', id], queryFn: ({ signal }) => api.getExpense(scope.storeId, id, { signal }),
  enabled: ready(scope) && Boolean(id), retry: false, staleTime: 0, gcTime: 0, refetchOnWindowFocus: false,
})
export const expenseConfirmationsQueryOptions = (api, scope, month) => ({
  queryKey: [...root(scope), 'confirmations', month], queryFn: ({ signal }) => api.getExpenseConfirmations(scope.storeId, month, { signal }),
  enabled: ready(scope) && /^(?!0000)\d{4}-(0[1-9]|1[0-2])$/.test(month ?? ''), retry: false, staleTime: 0,
})
export const expenseBanksQueryOptions = (api, scope, params) => ({
  queryKey: [...root(scope), 'banks', params.from, params.to, params.page ?? 0],
  queryFn: ({ signal }) => api.getExpenseBankTransactions(scope.storeId, params, { signal }), enabled: ready(scope), retry: false, staleTime: 0,
})
export const expenseDuplicatesQueryOptions = (api, scope, id, page = 0, enabled = true) => ({
  queryKey: [...root(scope), 'duplicates', id, page],
  queryFn: ({ signal }) => api.getExpenseDuplicateCandidates(scope.storeId, id, page, { signal }),
  enabled: ready(scope) && Boolean(id) && enabled, retry: false, staleTime: 0,
})

/** 비용 변경 후 전 기간 캐시를 갱신해 과거 월의 확인 해제도 함께 반영한다. */
export function expenseMutationOptions(api, scope, client, currentScope) {
  const keys = [root(scope), ...['profit', 'costs'].map((name) => ['sales', name, scope.memberId, scope.sessionEpoch, scope.storeId])]
  const changedKeys = (command) => ['classifyBank', 'bankCreate', 'bankLink', 'duplicate', 'payroll'].includes(command.type)
    ? [...keys, ...['cashflow', 'cashflow-transactions'].map((name) => ['sales', name, scope.memberId, scope.sessionEpoch, scope.storeId])]
    : keys
  return {
    retry: false,
    onMutate: (command) => Promise.all(changedKeys(command).map((queryKey) => client.cancelQueries({ queryKey }))),
    mutationFn: (command) => {
      if (!ready(scope) || !sameExpenseScope(scope, currentScope())) throw new Error('매장 또는 로그인 정보가 바뀌었어요. 다시 시도해 주세요.')
      switch (command.type) {
        case 'create': return api.createExpense(scope.storeId, command.input, command.key)
        case 'update': return api.updateExpense(scope.storeId, command.id, command.input)
        case 'status': return api.changeExpenseStatus(scope.storeId, command.id, command.status)
        case 'confirm': return api.confirmExpenseMonth(scope.storeId, command.month, command.category, command.status)
        case 'classifyBank': return api.classifyExpenseBank(scope.storeId, command.bankId, command.category)
        case 'bankCreate': return api.createExpenseFromBank(scope.storeId, command.bankId, command.input, command.key)
        case 'bankLink': return api.linkExpenseBank(scope.storeId, command.id, command.bankId)
        case 'duplicate': return api.resolveExpenseDuplicate(scope.storeId, command.id, command.input)
        case 'payroll': return api.replaceExpensePayroll(scope.storeId, command.id, command.parts)
        default: throw new Error('비용 저장 작업을 확인해 주세요.')
      }
    },
    onSettled: (_data, _error, command) => {
      // 응답을 받기 전에 DB 저장이 끝났을 수 있어 실패 때도 다시 읽는다. 다른 세션의 요청을 재실행하지 않는다.
      if (!sameExpenseScope(scope, currentScope())) return
      return Promise.all(changedKeys(command).map((queryKey) => client.invalidateQueries({ queryKey })))
    },
  }
}
