import { useEffect, useState } from 'react'
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import { useStoreScope } from '@/hooks/useStoreScope'
import { aiJobScope, savedJobId, useAiJobNoticeStore, useAiSheetOpen } from '@/store/useAiJobNoticeStore'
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

/**
 * 서버가 알려 주는 진행 중 AI 작업 번호 (#574, 없으면 null). enabled 일 때 한 번 읽는다.
 * 이 화면에서 새로 읽은 값만 준다 (예전에 읽어 둔 값이면 이미 끝난 작업일 수 있다). 이어 받을지는 부르는 훅이 정한다.
 */
function useRunningJobId(scope, key, fetchRunning, enabled) {
  const running = useQuery({
    queryKey: [...scope.root, 'running-job', ...key],
    queryFn: ({ signal }) => fetchRunning(signal),
    enabled: scope.ready && enabled,
    gcTime: 0,
    staleTime: 0,
    refetchOnWindowFocus: false,
    retry: false,
  })
  return running.isFetchedAfterMount ? running.data?.runningJob?.jobId ?? null : null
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

/**
 * 레시피 편집기 팝업에서 새로 등록한 품목을 레시피 품목 목록에 바로 넣고, 서버 목록도 다시 받는다.
 * 목록은 60초 동안 다시 받지 않아서, 넣지 않으면 고른 새 품목이 '사용 중지된 품목'으로 보인다
 */
export function useAddRecipeItem() {
  const scope = useMenuScope()
  const queryClient = useQueryClient()
  return (item) => {
    const key = [...scope.root, 'recipe-items']
    queryClient.setQueryData(key, (list) => (!list || list.some((entry) => entry.id === item.id) ? list : [...list, item]))
    return queryClient.invalidateQueries({ queryKey: key })
  }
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
 * 다시 들어오면 이 메뉴의 진행 중 초안 작업(#574)을 이어서 조회한다. 사장님이 새로 시작하면 이어 받은 작업은 버린다.
 * notify(기본 메뉴): 시작 · 이어 받은 작업을 기기에 남겨 화면을 떠나도 끝나면 AI 도우미가 알린다 (#585). 옵션 초안은 끝난 뒤 다시 볼 화면이 없어 남기지 않는다.
 *   이 화면이 기다리는 동안은 알리지 않고, 끝난 것을 먼저 보면 기기 기록에서 지운다.
 * draftJobId: 알림 링크(?draftJob=)로 들어오면 그 작업의 초안을 채운다. 이 메뉴의 초안(업무 키)이 아니면 쓰지 않는다.
 */
export function useRecipeDraft(menuId, { notify = false, draftJobId = null } = {}) {
  const scope = useMenuScope()
  const jobScope = aiJobScope(scope.memberId, scope.storeId)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  const forgetJob = useAiJobNoticeStore((state) => state.forgetJob)
  const [jobId, setJobId] = useState(() => draftJobId ?? null)
  const [touched, setTouched] = useState(false)
  const [resumedJobId, setResumedJobId] = useState(null)
  const runningJobId = useRunningJobId(scope, ['recipe-draft', menuId],
    (signal) => menuApi.getRecipeDraftRunningJob(scope.storeId, menuId, { signal }), Boolean(menuId) && !touched && !jobId)
  if (!jobId && !touched && runningJobId) {
    setJobId(runningJobId)
    setResumedJobId(runningJobId)
  }
  useEffect(() => {
    if (notify && resumedJobId) rememberJob(jobScope, 'RECIPE_DRAFT', resumedJobId, { menuId })
  }, [notify, resumedJobId, jobScope, rememberJob, menuId])
  const start = useMutation({
    mutationFn: () => menuApi.requestRecipeDraft(scope.storeId, menuId),
    onSuccess: (job) => {
      setJobId(job.jobId)
      if (notify) rememberJob(jobScope, 'RECIPE_DRAFT', job.jobId, { menuId })
    },
  })
  const job = useQuery({
    queryKey: [...scope.root, 'agent-job', jobId],
    queryFn: ({ signal }) => menuApi.getAgentJob(scope.storeId, jobId, { signal }),
    enabled: scope.ready && Boolean(jobId),
    refetchInterval: pollAgentJob(),
  })
  // 이 화면이 기다리는 동안은 AI 도우미가 알리지 않는다. 끝난 것을 먼저 보면 기기 기록에서 지운다 (화면을 닫은 뒤 늦게 알리지 않게)
  useAiSheetOpen(`RECIPE_DRAFT:${jobId}`, notify && Boolean(jobId))
  const finished = Boolean(jobId) && FINISHED.includes(job.data?.status)
  useEffect(() => {
    if (notify && finished) forgetJob(jobScope, 'RECIPE_DRAFT', jobId)
  }, [notify, finished, forgetJob, jobScope, jobId])
  const suggestionId = job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null
  const suggestion = useQuery({
    queryKey: [...scope.root, 'suggestion', suggestionId],
    queryFn: ({ signal }) => menuApi.getSuggestion(scope.storeId, suggestionId, { signal }),
    enabled: scope.ready && Boolean(suggestionId),
  })
  // 이 메뉴의 초안만 쓴다 (주소의 draftJob 을 바꿔도 다른 메뉴의 초안이 채워지지 않게)
  const draft = suggestion.data?.workflowKey === `recipe-draft:menu:${menuId}` ? suggestion.data : undefined
  const status = start.isPending ? 'STARTING' : start.error ? 'START_FAILED' : job.data?.status ?? (jobId ? 'PENDING' : 'IDLE')
  return {
    status, job: job.data, error: start.error ?? job.error ?? suggestion.error, suggestion: draft,
    // 작업 조회가 실패하면 진행 중으로 보지 않는다 (저장 버튼이 잠긴 채 남지 않게). 오류는 error 로 알린다
    running: start.isPending || (Boolean(jobId) && !job.isError && !FINISHED.includes(job.data?.status ?? 'PENDING')) || suggestion.isFetching,
    start: () => { setTouched(true); setJobId(null); start.mutate() },
    reset: () => { setTouched(true); setJobId(null); start.reset() },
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

/**
 * 신메뉴 추천 작업: 시작 → 작업 진행을 2초마다 조회 → 끝나면 추천 목록을 다시 읽는다.
 * 같은 매장의 추천이 진행 중이면 서버가 그 작업을 돌려준다 (200). 상태는 서버 코드 그대로 쓴다.
 * 작업 번호를 기기에 남겨 두어 화면을 떠났다 오거나 앱을 다시 열어도 진행 중인 작업을 이어서 보여 주고,
 * 끝나면 AI 도우미가 알린다 (AiJobAlerts 가 끝난 번호를 지운다).
 * 기기에 남은 작업이 없으면 서버의 진행 중 작업(#574)을 이어 받고 기기에도 남긴다 (다른 기기에서 시작한 경우 등).
 */
export function useNewMenuSuggest() {
  const scope = useMenuScope()
  const client = useQueryClient()
  const jobScope = aiJobScope(scope.memberId, scope.storeId)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  const forgetKind = useAiJobNoticeStore((state) => state.forgetKind)
  const [jobId, setJobId] = useState(() => savedJobId(useAiJobNoticeStore.getState(), jobScope, 'MENU'))
  // 사장님이 시작 · 다시 선택하면 서버가 알려 준 예전 작업을 다시 쓰지 않는다
  const [touched, setTouched] = useState(false)
  const [resumedJobId, setResumedJobId] = useState(null)
  const runningJobId = useRunningJobId(scope, ['new-menu'],
    (signal) => menuApi.getNewMenuRunningJob(scope.storeId, { signal }), !touched && !jobId)
  if (!jobId && !touched && runningJobId) {
    setJobId(runningJobId)
    setResumedJobId(runningJobId)
  }
  useEffect(() => {
    if (resumedJobId) rememberJob(jobScope, 'MENU', resumedJobId)
  }, [resumedJobId, jobScope, rememberJob])
  const start = useMutation({
    mutationFn: (request) => menuApi.startNewMenuSuggestion(scope.storeId, request),
    onSuccess: (job) => { setJobId(job.jobId); rememberJob(jobScope, 'MENU', job.jobId) },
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
    refetchInterval: pollAgentJob(),
  })
  const status = start.isPending ? 'STARTING' : start.error ? 'START_FAILED' : job.data?.status ?? (jobId ? 'PENDING' : 'IDLE')
  return {
    status, job: job.data, error: start.error ?? job.error,
    suggestionId: job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null,
    running: start.isPending || (Boolean(jobId) && !job.isError && !FINISHED.includes(job.data?.status ?? 'PENDING')),
    start: (request) => { setTouched(true); setJobId(null); forgetKind(jobScope, 'MENU'); start.mutate(request) },
    reset: () => { setTouched(true); setJobId(null); forgetKind(jobScope, 'MENU'); start.reset() },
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
 * 팝업에서 받은 추천을 우선 사용한다. 없는 메뉴만 시작하고 실패한 메뉴도 따로 남긴다.
 * 준비하며 작업이 생긴 메뉴(새로 시작 · 진행 중 작업 이어 받기)는 기기에 남겨, 팝업을 닫거나 화면을 떠나도 끝나면 AI 도우미가 알린다 (#585).
 * 팝업(open)이 열려 있으면 알리지 않고, 열린 동안 끝난 작업은 기기 기록에서 지운다 (닫은 뒤 늦게 알리지 않게).
 */
export function useMenuImproveReview({ open = false } = {}) {
  const scope = useMenuScope()
  const client = useQueryClient()
  const jobScope = aiJobScope(scope.memberId, scope.storeId)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  const forgetJob = useAiJobNoticeStore((state) => state.forgetJob)
  const [entries, setEntries] = useState([])
  const prepare = useMutation({
    mutationFn: (menuIds) => loadMenuImproveReview({ api: menuApi, client, queryRoot: scope.root, storeId: scope.storeId, menuIds, entries }),
    onSuccess: (next, menuIds) => {
      setEntries(next)
      next.filter((entry) => menuIds.includes(entry.menuId) && entry.jobId)
        .forEach((entry) => rememberJob(jobScope, 'MENU_IMPROVE', entry.jobId, { menuId: entry.menuId }))
    },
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
  useAiSheetOpen('MENU_IMPROVE', open)
  const finishedJobs = results.filter((entry) => entry.jobId && FINISHED.includes(entry.status)).map((entry) => entry.jobId).join(',')
  useEffect(() => {
    if (!open || !finishedJobs) return
    for (const jobId of finishedJobs.split(',')) forgetJob(jobScope, 'MENU_IMPROVE', jobId)
  }, [open, finishedJobs, forgetJob, jobScope])
  return {
    results, running, preparing: prepare.isPending, requestedMenuIds: prepare.isPending ? prepare.variables : [],
    start: (ids) => {
      const pendingIds = menuImproveRequestIds(ids, results)
      if (scope.ready && !running && pendingIds.length) prepare.mutate(pendingIds)
    },
  }
}
