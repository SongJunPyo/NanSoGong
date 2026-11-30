import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { integrationApi } from '@/api/integration'

// POS 메뉴 연결 (#155). 캐시는 회원 · 세션 · 매장으로 나눈다 (다른 매장 · 이전 로그인의 자료를 보여 주지 않는다)

function useScope() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return { storeId, ready: Boolean(memberId && storeId), root: ['pos-menu', memberId, epoch, storeId], menuRoot: ['menu', memberId, epoch, storeId] }
}

export function usePosIntegrations() {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'integrations'],
    queryFn: ({ signal }) => integrationApi.getIntegrations(scope.storeId, { provider: 'TOSS_PLACE', signal }),
    enabled: scope.ready,
  })
}

export function usePosMenuMappings(integrationId, status, page) {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'mappings', integrationId, status, page],
    queryFn: ({ signal }) => integrationApi.getPosMenuMappings(scope.storeId, integrationId, { status, page, signal }),
    enabled: scope.ready && Boolean(integrationId),
    placeholderData: (previous) => previous,
  })
}

/**
 * 불러오기 · 연결 바꾸기. mutateAsync((api, storeId) => api.xxx(storeId, …)).
 * 끝나면 연결 목록과 메뉴 자료(메뉴 목록의 'POS 연결됨' 표시)를 다시 읽는다.
 */
export function usePosMenuActions() {
  const scope = useScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: (work) => work(integrationApi, scope.storeId),
    onSettled: () => {
      client.invalidateQueries({ queryKey: scope.root })
      client.invalidateQueries({ queryKey: scope.menuRoot })
    },
  })
}
