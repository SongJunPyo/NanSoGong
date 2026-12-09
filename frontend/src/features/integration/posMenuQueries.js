import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useStoreScope } from '@/hooks/useStoreScope'
import { integrationApi } from '@/api/integration'
import { sameIntegration } from './posMenuModel'

// POS 메뉴 연결 (#155). 캐시는 회원 · 세션 · 매장으로 나눈다 (다른 매장 · 이전 로그인의 자료를 보여 주지 않는다)

function useScope() {
  const { memberId, epoch, storeId } = useStoreScope()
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

/** 설정 > POS 서비스 연동의 금융 연동 카드. 상태만 읽는다 (앱에서 금융을 연결 · 해제하는 기능은 없다) */
export function useFinanceIntegrations() {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'finance-integrations'],
    queryFn: ({ signal }) => integrationApi.getIntegrations(scope.storeId, { provider: 'OPEN_BANKING', signal }),
    enabled: scope.ready,
  })
}

export function usePosMenuMappings(integrationId, status, page) {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'mappings', integrationId, status, page],
    queryFn: ({ signal }) => integrationApi.getPosMenuMappings(scope.storeId, integrationId, { status, page, signal }),
    enabled: scope.ready && Boolean(integrationId),
    // 같은 POS 계정 안에서 상태 · 페이지를 바꿀 때만 이전 목록을 잠깐 보여 준다.
    // 계정이 바뀌면 이전 계정의 행(다른 연결 번호)을 보여 주지 않는다: 그 버튼으로 새 계정 주소에 요청하면 404 가 난다
    placeholderData: (previous, previousQuery) => (sameIntegration(previousQuery?.queryKey[5], integrationId) ? previous : undefined),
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
