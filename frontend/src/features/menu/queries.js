import { useState } from 'react'
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { menuApi } from '@/api/menu'
import { menuService } from './menuService'
import { analyzeMenuSales } from './menuLogic'

// ---- 서버 메뉴 API (메뉴 관리 · 메뉴 분석) ----
// 캐시는 회원 · 세션 · 매장으로 나눈다. 다른 매장 · 이전 로그인의 자료를 보여 주지 않는다.

function useMenuScope() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return { memberId, epoch, storeId, ready: Boolean(memberId && storeId), root: ['menu', memberId, epoch, storeId] }
}

export function useMenus() {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'list'],
    queryFn: ({ signal }) => menuApi.getMenus(scope.storeId, { signal }),
    enabled: scope.ready,
    staleTime: 30000,
  })
}

export function useMenuCategories() {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'categories'],
    queryFn: ({ signal }) => menuApi.getCategories(scope.storeId, { signal }),
    enabled: scope.ready,
    staleTime: 30000,
  })
}

export function useRecipe(menuId, { enabled = true } = {}) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'recipe', menuId],
    queryFn: ({ signal }) => menuApi.getRecipe(scope.storeId, menuId, { signal }),
    enabled: scope.ready && Boolean(menuId) && enabled,
  })
}

/** 옵션 여러 개의 레시피 (옵션 관리 · 미리보기) */
export function useRecipes(menuIds) {
  const scope = useMenuScope()
  return useQueries({
    queries: menuIds.map((menuId) => ({
      queryKey: [...scope.root, 'recipe', menuId],
      queryFn: ({ signal }) => menuApi.getRecipe(scope.storeId, menuId, { signal }),
      enabled: scope.ready,
    })),
  })
}

export function useMenuCost(menuId, { enabled = true } = {}) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'cost', menuId],
    queryFn: ({ signal }) => menuApi.getCost(scope.storeId, menuId, { signal }),
    enabled: scope.ready && Boolean(menuId) && enabled,
    retry: false,
  })
}

/** 레시피 재료로 고를 사용 중 품목 */
export function useRecipeItems() {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'recipe-items'],
    queryFn: ({ signal }) => menuApi.getRecipeItems(scope.storeId, { signal }),
    enabled: scope.ready,
    staleTime: 60000,
  })
}

export function useMenuAnalysis(range, group) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'analysis', range.from, range.to, group],
    queryFn: ({ signal }) => menuApi.getAnalysis(scope.storeId, { ...range, group }, { signal }),
    enabled: scope.ready,
    retry: false,
  })
}

/**
 * 메뉴 변경. mutateAsync((api, storeId) => api.xxx(storeId, …)) 로 부른다.
 * 성공 · 실패와 관계없이 이 매장의 메뉴 자료를 다시 읽는다 (일부만 저장된 경우에도 화면이 서버와 같게).
 */
export function useMenuActions() {
  const scope = useMenuScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: (work) => work(menuApi, scope.storeId),
    onSettled: () => client.invalidateQueries({ queryKey: scope.root }),
  })
}

const FINISHED = ['SUCCEEDED', 'FAILED', 'CANCELED', 'SUPERSEDED']

/**
 * AI 레시피 초안: 시작(POST …/recipe-drafts) → 작업 진행을 2초마다 조회 → 끝나면 제안을 읽는다.
 * 같은 메뉴의 초안이 진행 중이면 서버가 그 작업을 돌려준다. 상태는 서버가 준 코드 그대로 쓴다.
 */
export function useRecipeDraft(menuId) {
  const scope = useMenuScope()
  const [jobId, setJobId] = useState(null)
  const start = useMutation({
    mutationFn: () => menuApi.requestRecipeDraft(scope.storeId, menuId),
    onSuccess: (job) => setJobId(job.jobId),
  })
  const job = useQuery({
    queryKey: [...scope.root, 'agent-job', jobId],
    queryFn: ({ signal }) => menuApi.getAgentJob(scope.storeId, jobId, { signal }),
    enabled: scope.ready && Boolean(jobId),
    // 조회가 실패하면(403 · 404 · 네트워크) 더 묻지 않는다. 끝난 작업도 멈춘다
    refetchInterval: (query) => query.state.status === 'error' || FINISHED.includes(query.state.data?.status) ? false : 2000,
  })
  const suggestionId = job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null
  const suggestion = useQuery({
    queryKey: [...scope.root, 'suggestion', suggestionId],
    queryFn: ({ signal }) => menuApi.getSuggestion(scope.storeId, suggestionId, { signal }),
    enabled: scope.ready && Boolean(suggestionId),
  })
  const status = start.isPending ? 'STARTING' : start.error ? 'START_FAILED' : job.data?.status ?? (jobId ? 'PENDING' : 'IDLE')
  return {
    status, job: job.data, error: start.error ?? job.error ?? suggestion.error, suggestion: suggestion.data,
    // 작업 조회가 실패하면 진행 중으로 보지 않는다 (저장 버튼이 잠긴 채 남지 않게). 오류는 error 로 알린다
    running: start.isPending || (Boolean(jobId) && !job.isError && !FINISHED.includes(job.data?.status ?? 'PENDING')) || suggestion.isFetching,
    start: () => { setJobId(null); start.mutate() },
    reset: () => { setJobId(null); start.reset() },
  }
}

// ---- 시연 데이터 (AI 메뉴 추천 화면 · 추가 완료 화면 전용) ----
// AI 메뉴 추천(NEW_MENU_SUGGEST)이 아직 없어서 추천 화면은 브라우저 시연 데이터를 쓴다. 실제 메뉴 · DB 와 섞지 않는다.

const demoKey = (storeId) => ['menu-demo', 'workspace', storeId]

export function useMenuDemoWorkspace() {
  const storeId = useStoreSelection((state) => state.storeId)
  return useQuery({ queryKey: demoKey(storeId), queryFn: () => menuService.getWorkspace(storeId), staleTime: 30000 })
}

export function useMenuDemoActions() {
  const storeId = useStoreSelection((state) => state.storeId)
  const client = useQueryClient()
  return useMutation({
    mutationFn: (action) => menuService.execute(storeId, action),
    onSuccess: ({ workspace }) => client.setQueryData(demoKey(storeId), workspace),
  })
}

export function useMenuDemoAnalysis(filters) {
  const storeId = useStoreSelection((state) => state.storeId)
  const workspace = useMenuDemoWorkspace()
  const query = useQuery({
    queryKey: ['menu-demo', 'analysis', storeId, workspace.data?.revision, filters],
    enabled: Boolean(workspace.data),
    queryFn: async () => analyzeMenuSales(workspace.data, filters),
    staleTime: 30000,
  })
  return { ...query, error: workspace.error ?? query.error, isPending: workspace.isPending || query.isPending }
}

export function useMenuRecommendationAction(onStage) {
  const storeId = useStoreSelection((state) => state.storeId)
  const client = useQueryClient()
  return useMutation({
    mutationFn: (kind) => menuService.generateRecommendation(storeId, kind, onStage),
    onSuccess: ({ workspace }) => client.setQueryData(demoKey(storeId), workspace),
  })
}
