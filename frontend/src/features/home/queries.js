import { useEffect, useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useAuthStore } from '@/store/useAuthStore'
import * as api from '@/api/home'
import { getStore } from '@/api/store'
import { inventoryApi } from '@/api/inventory'
import { homeQueryOptions, homeCalendarQueryOptions, homeLocalEventsKey, homeBriefingKey, homeAnalysisJobQueryOptions, homeSuggestionsQueryOptions, homeShortagesQueryOptions, withStartedAnalysis } from './homeQueries'
import { HOME_ANALYSIS_JOB_FINISHED, HOME_ANALYSIS_JOB_WAIT_MS, HOME_ANALYSIS_PENDING_WAIT_MS, nextWatchedJobId, staleRunningJob } from './homeAnalysisModel'

export function useHomeScope() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const sessionEpoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return { memberId, sessionEpoch, storeId }
}

export const useHome = () => useQuery(homeQueryOptions(api, useHomeScope(), 'overview'))
export const useHomeBriefing = (params) => useQuery(homeQueryOptions(api, useHomeScope(), 'briefing', params))
export const useHomeCalendar = (params) => useQuery(homeCalendarQueryOptions(api, useHomeScope(), params))
export const useHomeStore = () => useQuery(homeQueryOptions({ getStore }, useHomeScope(), 'store'))
export const useHomeShortages = () => useQuery(homeShortagesQueryOptions(inventoryApi, useHomeScope()))

export const useHomeSuggestions = (page) => useQuery(homeSuggestionsQueryOptions(api, useHomeScope(), page))

/**
 * 홈 AI 운영 분석 (#368). 결과는 브리핑의 aiAnalysis 를 읽고, 진행 중 작업은 2초마다 조회한다.
 * autoStart: 화면에 들어올 때 시작 API 를 한 번 부른다 (오늘 작업이 없을 때만 서버가 새로 시작. 계약 contracts/home-analysis).
 * 작업이 끝나는 순간 브리핑을 다시 읽는다. 부르는 화면은 회원 · 세션 · 매장이 바뀌면 다시 그려지게(key) 둔다
 */
export function useHomeAnalysis(briefing, { autoStart = false } = {}) {
  const scope = useHomeScope()
  const client = useQueryClient()
  const section = briefing.isError ? null : briefing.data?.aiAnalysis
  const data = section?.available ? section.data : null
  // 시작 응답 · 브리핑의 진행 중 작업을 지켜보고, 다른 진행 중 작업이 오면 바꾸고, 끝나서 브리핑을 다시 읽으면 놓는다 (nextWatchedJobId)
  const [watchedJobId, setWatchedJobId] = useState(null)
  const [settledJobId, setSettledJobId] = useState(null)
  const jobId = nextWatchedJobId(watchedJobId, { runningJobId: data?.runningJob?.jobId ?? null, settledJobId })
  if (jobId !== watchedJobId) setWatchedJobId(jobId)
  // 끝난 걸 아는 작업이 브리핑에 진행 중으로 남아 있으면(작업 종료 전 값) 그 표시를 무시하고 브리핑을 같은 작업당 한 번 더 읽는다
  const staleRunning = staleRunningJob(data, settledJobId)
  const viewSection = staleRunning ? { ...section, data: { ...data, runningJob: null } } : section
  const recheckedJobId = useRef(null)
  useEffect(() => {
    if (!staleRunning || recheckedJobId.current === settledJobId) return
    recheckedJobId.current = settledJobId
    client.invalidateQueries({ queryKey: homeBriefingKey(scope) })
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 남은 진행 중 표시를 처음 볼 때 한 번
  }, [staleRunning, settledJobId])
  // 시작 응답은 브리핑 AI 칸과 같은 모양이라 브리핑을 다시 읽지 않고 그 칸만 바꾼다 (홈 진입마다 서버 계산 한 번 줄이기, PR #431 리뷰).
  // 브리핑을 읽는 중에 응답이 오면 그 브리핑이 작업 생성 전 값일 수 있어, 다 읽은 뒤에 응답을 덮는다
  const pendingStart = useRef(null)
  const applyStart = (started) => client.setQueriesData({ queryKey: homeBriefingKey(scope) }, (old) => withStartedAnalysis(old, started))
  const start = useMutation({
    mutationFn: ({ refresh }) => api.startHomeAnalysis(scope.storeId, { refresh }),
    onSuccess: (started) => {
      if (started?.runningJob?.jobId) setWatchedJobId(started.runningJob.jobId)
      if (!started) client.invalidateQueries({ queryKey: homeBriefingKey(scope) })
      else if (client.isFetching({ queryKey: homeBriefingKey(scope) })) pendingStart.current = started
      else applyStart(started)
    },
    // 응답만 끊겼을 수 있다. 브리핑을 다시 읽어 실제로 접수된 작업이 있으면 그 작업을 지켜본다
    onError: () => client.invalidateQueries({ queryKey: homeBriefingKey(scope) }),
  })
  useEffect(() => {
    if (briefing.isFetching || !pendingStart.current) return
    applyStart(pendingStart.current)
    pendingStart.current = null
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 브리핑을 다 읽은 순간 한 번
  }, [briefing.isFetching])
  // 새 진행 중 작업이나 새 결과가 보이면 이전 시작 요청의 실패 문구를 지운다 (응답만 끊겼다가 접수된 경우 등)
  const runningJobId = data?.runningJob?.jobId ?? null
  const resultJobId = data?.resultJobId ?? null
  useEffect(() => {
    if (start.isError && (runningJobId || resultJobId)) start.reset()
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 서버가 준 작업 · 결과가 바뀔 때만
  }, [runningJobId, resultJobId])
  const autoStarted = useRef(false)
  useEffect(() => {
    if (!autoStart || autoStarted.current || !scope.memberId || !scope.storeId) return
    autoStarted.current = true
    start.mutate({ refresh: false })
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 화면에 들어올 때 한 번만 (scope 가 바뀌면 화면이 새로 그려진다)
  }, [autoStart, scope.memberId, scope.storeId])
  // 한 작업을 오래 지켜봐도 끝나지 않으면 조회를 멈춘다. '다시 확인'하면 처음부터 다시 잰다
  const [overdueJobId, setOverdueJobId] = useState(null)
  const [waitRound, setWaitRound] = useState(0)
  const overdue = Boolean(jobId) && overdueJobId === jobId
  const jobOptions = homeAnalysisJobQueryOptions(api, scope, jobId, HOME_ANALYSIS_JOB_FINISHED)
  const job = useQuery(overdue ? { ...jobOptions, refetchInterval: false } : jobOptions)
  const current = jobId ? job.data ?? (data?.runningJob?.jobId === jobId ? data.runningJob : null) : null
  const jobStatus = current?.status
  const jobFinished = HOME_ANALYSIS_JOB_FINISHED.includes(jobStatus)
  useEffect(() => {
    if (!jobId || !jobFinished) return
    // 끝난 순간 브리핑을 다시 읽고, 다 읽으면 이 작업을 놓는다 (결과 · failedJob 은 브리핑 값만 쓴다)
    client.invalidateQueries({ queryKey: homeBriefingKey(scope) }).then(() => setSettledJobId(jobId))
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 끝난 순간 한 번만
  }, [jobStatus, jobId])
  useEffect(() => {
    if (!jobId || jobFinished) return undefined
    const timer = setTimeout(() => setOverdueJobId(jobId), jobStatus === 'PENDING' ? HOME_ANALYSIS_PENDING_WAIT_MS : HOME_ANALYSIS_JOB_WAIT_MS)
    return () => clearTimeout(timer)
  }, [jobId, jobFinished, jobStatus, waitRound])
  return {
    section: viewSection,
    pending: briefing.isPending,
    error: briefing.isError ? briefing.error : null,
    job: current,
    jobError: job.error,
    overdue,
    // 자동 시작의 실패는 서버가 200 + failedJob 으로 준다. 여기 오는 것은 다시 분석의 접수 실패(503 · 500) · 권한 · 연결 오류
    startError: start.error,
    starting: start.isPending,
    // 작업이 끝났지만 브리핑을 아직 다시 읽지 못함 → 진행 중처럼 둔다 (옛 브리핑의 '결과 없음' · 버튼을 보이지 않게)
    settling: (Boolean(jobId) && jobFinished && settledJobId !== jobId) || (staleRunning && briefing.isFetching),
    request: (refresh) => { if (start.isPending) return; start.reset(); start.mutate({ refresh }) },
    recheck: () => { setOverdueJobId(null); setWaitRound((round) => round + 1); job.refetch() },
    retry: () => briefing.refetch(),
  }
}

export function useLocalHomeEvents() {
  const scope = useHomeScope()
  return useQuery({ queryKey: homeLocalEventsKey(scope), queryFn: () => api.getLocalHomeEvents(scope), enabled: Boolean(scope.memberId && scope.storeId) })
}

export function useAddHomeEvent() {
  const scope = useHomeScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: async (input) => ({ scope, event: await api.addLocalHomeEvent(scope, input) }),
    onSuccess: ({ scope: savedScope }) => client.invalidateQueries({ queryKey: homeLocalEventsKey(savedScope), exact: true }),
  })
}
