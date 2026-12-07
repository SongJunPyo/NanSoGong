import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { integrationApi } from '@/api/integration'

// 제휴 쇼핑몰 연결 (#465). 캐시는 회원 · 세션 · 매장으로 나눈다 (다른 매장 · 이전 로그인의 자료를 보여 주지 않는다)

function useScope() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return { storeId, ready: Boolean(memberId && storeId), root: ['mall-connect', memberId, epoch, storeId] }
}

export function useMallConnections() {
  const scope = useScope()
  return useQuery({
    queryKey: scope.root,
    queryFn: ({ signal }) => integrationApi.getMallConnections(scope.storeId, { signal }),
    enabled: scope.ready,
  })
}

/** 연결 시작 · 콜백 · 끊기. 끝나면 목록을 다시 읽는다 */
export function useMallConnectActions() {
  const scope = useScope()
  const client = useQueryClient()
  const settle = { onSettled: () => client.invalidateQueries({ queryKey: scope.root }) }
  const start = useMutation({ mutationFn: (mallKey) => integrationApi.startMallConnect(scope.storeId, mallKey) })
  const complete = useMutation({
    mutationFn: ({ mallKey, state, code }) => integrationApi.completeMallConnect(scope.storeId, mallKey, { state, code }),
    ...settle,
  })
  const disconnect = useMutation({ mutationFn: (integrationId) => integrationApi.disconnectIntegration(scope.storeId, integrationId), ...settle })
  return { ready: scope.ready, start, complete, disconnect }
}
