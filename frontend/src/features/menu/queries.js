import { useEffect, useState } from 'react'
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import { useStoreScope } from '@/hooks/useStoreScope'
import { menuJobScope, useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'
import { menuApi } from '@/api/menu'
import { AGENT_JOB_FINISHED as FINISHED, pollAgentJob } from '@/utils/agentJob'
import { loadMenuSuggestionReview } from './menuSuggestionReviewModel'
import { loadMenuImproveReview, menuImproveRequestIds } from './menuImproveReviewModel'
import { recentRange, trendKeywordsView } from './menuModel'

// ---- 서버 메뉴 API (메뉴 관리 · 메뉴 분석 · AI 신메뉴 추천) ----
// 캐시는 회원 · 세션 · 매장으로 나눈다. 다른 매장 · 이전 로그인의 자료를 보여 주지 않는다.

function useMenuScope() {
  const { memberId, epoch, storeId } = useStoreScope()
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
export function useRecipeItems({ enabled = true } = {}) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'recipe-items'],
    queryFn: ({ signal }) => menuApi.getRecipeItems(scope.storeId, { signal }),
    enabled: scope.ready && enabled,
    staleTime: 60000,
  })
}

/** 메뉴 후보의 최근 2주 일별 검색 관심도. 추천 생성과 독립적인 기존 읽기 API를 사용한다. */
export function useMenuSearchTrends(keywords, { enabled = true } = {}) {
  const scope = useMenuScope()
  const range = recentRange(14)
  const groups = [...new Set((keywords ?? []).map((keyword) => keyword.trim()).filter(Boolean))].slice(0, 5)
  return useQuery({
    queryKey: [...scope.root, 'search-trends', range, groups],
    queryFn: ({ signal }) => menuApi.getSearchTrends(scope.storeId, {
      startDate: range.from, endDate: range.to, timeUnit: 'date',
      keywordGroups: groups.map((name) => ({ groupName: name, keywords: [name] })),
    }, { signal }),
    enabled: scope.ready && enabled && groups.length > 0,
    retry: false,
    staleTime: 60 * 60_000,
    refetchOnWindowFocus: false,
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
    refetchInterval: pollAgentJob(),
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

/** 목록에 없는 과거 형식도 공통 제안 조회의 매장 권한 검사를 거쳐 원문을 읽는다. */
export function useMenuSuggestionReview(suggestionId) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'suggestion-review', suggestionId],
    queryFn: ({ signal }) => loadMenuSuggestionReview(menuApi, scope.storeId, suggestionId, { signal }),
    enabled: scope.ready && Boolean(suggestionId),
    retry: false,
    staleTime: 0,
  })
}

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

/**
 * 요즘 카페 트렌드 키워드 (#441 · #442). 2주에 한 번 바뀌는 전국 공통 결과라 1시간 동안 다시 묻지 않는다.
 * 실패하면 화면이 버튼을 숨기므로 다시 시도하지 않는다. data 는 trendKeywordsView 결과 (키워드가 없으면 null)
 */
export function useTrendKeywords({ enabled = true } = {}) {
  const scope = useMenuScope()
  return useQuery({
    queryKey: [...scope.root, 'trend-keywords'],
    queryFn: ({ signal }) => menuApi.getTrendKeywords(scope.storeId, { signal }),
    select: trendKeywordsView,
    enabled: scope.ready && enabled,
    staleTime: 60 * 60 * 1000,
    retry: false,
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

/** 신메뉴 추천 작업 진행: 2초마다 조회하고, 끝난 상태로 바뀔 때 한 번만 추천 목록을 다시 읽는다. 팝업과 화면 밖 알림이 같은 캐시를 쓴다 */
function useNewMenuSuggestJob(scope, jobId) {
  const client = useQueryClient()
  return useQuery({
    queryKey: [...scope.root, 'agent-job', jobId],
    queryFn: async ({ signal }) => {
      const before = client.getQueryData([...scope.root, 'agent-job', jobId])
      const data = await menuApi.getAgentJob(scope.storeId, jobId, { signal })
      if (FINISHED.includes(data.status) && !FINISHED.includes(before?.status)) client.invalidateQueries({ queryKey: [...scope.root, 'new-menu-suggestions'] })
      return data
    },
    enabled: scope.ready && Boolean(jobId),
    refetchOnWindowFocus: false,
    refetchInterval: pollAgentJob(),
  })
}

/**
 * 신메뉴 추천 작업: 시작 → 작업 진행을 2초마다 조회 → 끝나면 추천 목록을 다시 읽는다.
 * 같은 매장의 추천이 진행 중이면 서버가 그 작업을 돌려준다 (200). 상태는 서버 코드 그대로 쓴다.
 * 작업 번호를 기기에 남겨 두어 화면을 떠났다 오거나 앱을 다시 열어도 진행 중인 작업을 이어서 보여 준다 (끝나면 useNewMenuSuggestAlert 가 지운다).
 */
export function useNewMenuSuggest() {
  const scope = useMenuScope()
  const jobScope = menuJobScope(scope.memberId, scope.storeId)
  const savedJobId = useAiJobNoticeStore((state) => state.menuJobs[jobScope] ?? null)
  const rememberMenuJob = useAiJobNoticeStore((state) => state.rememberMenuJob)
  const forgetMenuJob = useAiJobNoticeStore((state) => state.forgetMenuJob)
  const [jobId, setJobId] = useState(savedJobId)
  const start = useMutation({
    mutationFn: (request) => menuApi.startNewMenuSuggestion(scope.storeId, request),
    onSuccess: (job) => { setJobId(job.jobId); rememberMenuJob(jobScope, job.jobId) },
  })
  const job = useNewMenuSuggestJob(scope, jobId)
  const status = start.isPending ? 'STARTING' : start.error ? 'START_FAILED' : job.data?.status ?? (jobId ? 'PENDING' : 'IDLE')
  return {
    status, job: job.data, error: start.error ?? job.error,
    suggestionId: job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null,
    running: start.isPending || (Boolean(jobId) && !job.isError && !FINISHED.includes(job.data?.status ?? 'PENDING')),
    start: (request) => { setJobId(null); forgetMenuJob(jobScope); start.mutate(request) },
    reset: () => { setJobId(null); forgetMenuJob(jobScope); start.reset() },
  }
}

/**
 * 화면 밖 알림: 기기에 남은 신메뉴 추천 작업을 어느 화면에서든 계속 확인하고, 끝나면 onFinished(job) 를 한 번 부른다.
 * 작업이 없거나(404) 권한이 없으면(403) 알리지 않고 남은 번호만 지운다.
 */
export function useNewMenuSuggestAlert(onFinished) {
  const scope = useMenuScope()
  const jobScope = menuJobScope(scope.memberId, scope.storeId)
  const jobId = useAiJobNoticeStore((state) => state.menuJobs[jobScope] ?? null)
  const forgetMenuJob = useAiJobNoticeStore((state) => state.forgetMenuJob)
  const job = useNewMenuSuggestJob(scope, jobId)
  const finished = FINISHED.includes(job.data?.status) ? job.data : null
  useEffect(() => {
    if (!jobId) return
    // 작업이 없거나 권한이 없을 때만 지운다. 네트워크 오류면 남겨 두고 다음에 앱을 열 때 다시 확인한다
    if ([403, 404].includes(job.error?.status)) { forgetMenuJob(jobScope, jobId); return }
    if (!finished || finished.jobId !== jobId) return
    forgetMenuJob(jobScope, jobId)
    onFinished(finished)
  }, [jobId, jobScope, finished, job.error, forgetMenuJob, onFinished])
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

/** 팝업에서 받은 추천을 우선 사용한다. 없는 메뉴만 시작하고 실패한 메뉴도 따로 남긴다. */
export function useMenuImproveReview() {
  const scope = useMenuScope()
  const client = useQueryClient()
  const [entries, setEntries] = useState([])
  const prepare = useMutation({
    mutationFn: (menuIds) => loadMenuImproveReview({ api: menuApi, client, queryRoot: scope.root, storeId: scope.storeId, menuIds, entries }),
    onSuccess: setEntries,
  })
  const jobs = useQueries({ queries: entries.map((entry) => ({
    queryKey: [...scope.root, 'improve-job', entry.menuId, entry.jobId],
    queryFn: async ({ signal }) => {
      const job = await menuApi.getAgentJob(scope.storeId, entry.jobId, { signal })
      if (job.status === 'SUCCEEDED') client.invalidateQueries({ queryKey: [...scope.root, 'improve-suggestions', entry.menuId] })
      return job
    },
    enabled: scope.ready && Boolean(entry.jobId),
    refetchOnWindowFocus: false,
    refetchInterval: pollAgentJob(),
    retry: false,
  })) })
  const results = entries.map((entry, index) => ({ ...entry,
    suggestionId: entry.suggestionId ?? (jobs[index]?.data?.status === 'SUCCEEDED' ? jobs[index].data.suggestionId : null),
    status: jobs[index]?.data?.status,
    error: entry.error ?? jobs[index]?.error,
  }))
  const running = prepare.isPending || results.some((entry) => entry.jobId && !entry.error && !FINISHED.includes(entry.status ?? 'PENDING'))
  return {
    results, running, preparing: prepare.isPending, requestedMenuIds: prepare.isPending ? prepare.variables : [],
    start: (ids) => {
      const pendingIds = menuImproveRequestIds(ids, results)
      if (scope.ready && !running && pendingIds.length) prepare.mutate(pendingIds)
    },
  }
}
