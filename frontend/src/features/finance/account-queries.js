const root = ({ memberId, sessionEpoch, storeId }) => ['finance', 'accounts', memberId, sessionEpoch, storeId]
export const sameFinanceScope = (a, b) => a.memberId === b.memberId && a.sessionEpoch === b.sessionEpoch && a.storeId === b.storeId

export const financeAccountsQueryOptions = (api, scope, page = 0, enabled = true) => ({
  queryKey: [...root(scope), page],
  queryFn: ({ signal }) => api.getFinanceAccounts(scope.storeId, { page, signal }),
  enabled: Boolean(enabled && scope.memberId && scope.storeId), retry: false,
})

/** 포함 설정은 기존 비용을 지우지 않는다. 은행 조회·비용 연결 후보만 다시 읽는다. */
export function financeAccountMutationOptions(api, scope, client, currentScope) {
  const affected = [root(scope), ['finance', 'funds-plan', scope.memberId, scope.sessionEpoch, scope.storeId], ...['cashflow', 'cashflow-transactions', 'expenses'].map((name) => ['sales', name, scope.memberId, scope.sessionEpoch, scope.storeId])]
  return {
    retry: false,
    onMutate: () => Promise.all(affected.map((queryKey) => client.cancelQueries({ queryKey }))),
    mutationFn: ({ accountId, included }) => {
      if (!scope.memberId || !scope.storeId || !sameFinanceScope(scope, currentScope())) throw new Error('매장 또는 로그인 정보가 바뀌었어요. 다시 시도해 주세요.')
      return api.setFinanceAccountIncluded(scope.storeId, accountId, included)
    },
    onSettled: () => {
      // 실패여도 서버 저장 후 응답만 유실됐을 수 있다. 새 세션의 요청을 재실행하지 않는다.
      if (!sameFinanceScope(scope, currentScope())) return
      return Promise.all(affected.map((queryKey) => client.invalidateQueries({ queryKey })))
    },
  }
}
