import { useState } from 'react'
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { menuApi } from '@/api/menu'

// ---- 서버 메뉴 API (메뉴 관리 · 메뉴 분석 · AI 신메뉴 추천) ----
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

// ---- AI 신메뉴 추천 (UF-16 2~5단계) ----

export function useNewMenuSuggestions() {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'new-menu-suggestions'],
    queryFn: ({ signal }) => menuApi.getNewMenuSuggestions(scope.storeId, { signal }),
    enabled: scope.ready,
  })
}

/** 추천 상세: 서버가 지금 품목 · 단가로 다시 계산하므로 열 때마다 새로 읽는다 */
export function useNewMenuSuggestion(suggestionId) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'new-menu-suggestion', suggestionId],
    queryFn: ({ signal }) => menuApi.getNewMenuSuggestion(scope.storeId, suggestionId, { signal }),
    enabled: scope.ready && Boolean(suggestionId),
    staleTime: 0,
  })
}

export function useMenuSetting() {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'setting'],
    queryFn: ({ signal }) => menuApi.getMenuSetting(scope.storeId, { signal }),
    enabled: scope.ready,
  })
}

/**
 * 신메뉴 추천 작업: 시작 → 작업 진행을 2초마다 조회 → 끝나면 추천 목록을 다시 읽는다.
 * 같은 매장의 추천이 진행 중이면 서버가 그 작업을 돌려준다 (200). 상태는 서버 코드 그대로 쓴다.
 */
export function useNewMenuSuggest() {
  const scope = useMenuScope()
  const client = useQueryClient()
  const [jobId, setJobId] = useState(null)
  const start = useMutation({
    mutationFn: (focus) => menuApi.startNewMenuSuggestion(scope.storeId, focus),
    onSuccess: (job) => setJobId(job.jobId),
  })
  const job = useQuery({
    queryKey: [...scope.root, 'agent-job', jobId],
    queryFn: async ({ signal }) => {
      const before = client.getQueryData([...scope.root, 'agent-job', jobId])
      const data = await menuApi.getAgentJob(scope.storeId, jobId, { signal })
      // 끝난 상태로 바뀔 때 한 번만 목록을 다시 읽는다
      if (FINISHED.includes(data.status) && !FINISHED.includes(before?.status)) client.invalidateQueries({ queryKey: [...scope.root, 'new-menu-suggestions'] })
      return data
    },
    enabled: scope.ready && Boolean(jobId),
    refetchOnWindowFocus: false,
    refetchInterval: (query) => query.state.status === 'error' || FINISHED.includes(query.state.data?.status) ? false : 2000,
  })
  const status = start.isPending ? 'STARTING' : start.error ? 'START_FAILED' : job.data?.status ?? (jobId ? 'PENDING' : 'IDLE')
  return {
    status, job: job.data, error: start.error ?? job.error,
    suggestionId: job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null,
    running: start.isPending || (Boolean(jobId) && !job.isError && !FINISHED.includes(job.data?.status ?? 'PENDING')),
    start: (focus) => { setJobId(null); start.mutate(focus) },
    reset: () => { setJobId(null); start.reset() },
  }
}

// ---- AI 메뉴 개선 추천 (UF-16 2단계, #138 · #185) ----
// 원가 · 이익이 나빠진 메뉴의 개선 방향 · 새 이름 · 참고 판매가. 추천만 보여 주고 메뉴를 바꾸지 않는다.

/** 개선 후보: 서버가 지금 레시피 · 단가 · 목표 원가율로 계산한다 (메뉴 · 설정을 바꾸면 useMenuActions 가 다시 읽게 한다) */
export function useImproveCandidates() {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'improve-candidates'],
    queryFn: ({ signal }) => menuApi.getImproveCandidates(scope.storeId, { signal }),
    enabled: scope.ready,
    retry: false,
  })
}

/** 한 메뉴의 개선 추천 목록 (최근 것부터) */
export function useImproveSuggestions(menuId) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'improve-suggestions', menuId],
    queryFn: ({ signal }) => menuApi.getImproveSuggestions(scope.storeId, menuId, { signal }),
    enabled: scope.ready && Boolean(menuId),
  })
}

/** 개선 추천 상세: 서버가 지금 원가 · 목표 원가율로 다시 계산하므로 열 때마다 새로 읽는다 */
export function useImproveSuggestion(menuId, suggestionId) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'improve-suggestion', menuId, suggestionId],
    queryFn: ({ signal }) => menuApi.getImproveSuggestion(scope.storeId, menuId, suggestionId, { signal }),
    enabled: scope.ready && Boolean(menuId) && Boolean(suggestionId),
    staleTime: 0,
  })
}

/**
 * 개선 추천 작업 (한 번에 한 메뉴): 시작 → 작업 진행을 2초마다 조회 → 끝나면 그 메뉴의 추천 목록을 다시 읽는다.
 * 같은 메뉴의 추천이 진행 중이면 서버가 그 작업을 돌려준다 (200). 상태는 서버 코드 그대로 쓴다.
 */
export function useMenuImproveSuggest() {
  const scope = useMenuScope()
  const client = useQueryClient()
  const [run, setRun] = useState({ menuId: null, jobId: null })
  const start = useMutation({
    mutationFn: (menuId) => menuApi.startImproveSuggestion(scope.storeId, menuId),
    onSuccess: (job, menuId) => setRun({ menuId, jobId: job.jobId }),
  })
  const job = useQuery({
    queryKey: [...scope.root, 'agent-job', run.jobId],
    queryFn: async ({ signal }) => {
      const before = client.getQueryData([...scope.root, 'agent-job', run.jobId])
      const data = await menuApi.getAgentJob(scope.storeId, run.jobId, { signal })
      // 끝난 상태로 바뀔 때 한 번만 그 메뉴의 추천 목록을 다시 읽는다
      if (FINISHED.includes(data.status) && !FINISHED.includes(before?.status)) client.invalidateQueries({ queryKey: [...scope.root, 'improve-suggestions', run.menuId] })
      return data
    },
    enabled: scope.ready && Boolean(run.jobId),
    refetchOnWindowFocus: false,
    refetchInterval: (query) => query.state.status === 'error' || FINISHED.includes(query.state.data?.status) ? false : 2000,
  })
  const menuId = start.isPending ? start.variables : start.error ? start.variables : run.menuId
  const status = start.isPending ? 'STARTING' : start.error ? 'START_FAILED' : job.data?.status ?? (run.jobId ? 'PENDING' : 'IDLE')
  return {
    menuId, status, job: job.data, error: start.error ?? job.error,
    suggestionId: job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null,
    running: start.isPending || (Boolean(run.jobId) && !job.isError && !FINISHED.includes(job.data?.status ?? 'PENDING')),
    start: (id) => { setRun({ menuId: null, jobId: null }); start.mutate(id) },
    reset: () => { setRun({ menuId: null, jobId: null }); start.reset() },
  }
}
