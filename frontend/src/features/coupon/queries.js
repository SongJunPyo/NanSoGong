import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import * as couponApi from '@/api/coupon'
import { couponApi as couponHttp, getCalendarCoupons } from '@/api/coupon'
import { useStoreScope } from '@/hooks/useStoreScope'
import { couponReadScopeKey, promotionsQueryOptions, promotionPerformanceQueryOptions, promotionRedemptionsQueryOptions } from './coupon-read-queries'
import { JOB_FINISHED, OPEN_STATUSES } from './promotionModel'
import { pollAgentJob } from '@/utils/agentJob'
import { aiJobScope, savedJobId, useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'

export function useCouponReadScope() {
  const { memberId, epoch: sessionEpoch, storeId } = useStoreScope()
  return { memberId, sessionEpoch, storeId }
}

// ---- AI 쿠폰 추천 · 결정 (UF-07, #151 · #226) ----
// 캐시는 회원 · 세션 · 매장으로 나눈다. 다른 매장 · 이전 로그인의 추천을 보여 주지 않는다.

function useCouponAgentScope() {
  const scope = useCouponReadScope()
  return { ...scope, ready: Boolean(scope.memberId && scope.storeId), root: ['coupon', 'agent', scope.memberId, scope.sessionEpoch, scope.storeId] }
}

/**
 * 승인한 쿠폰의 POS 반영 결과 (#227 · #393). 반영 대기면 5초마다 다시 읽는다 (서버 작업이 1분마다 확인하고, POS 플러그인이 받아 가면 완료).
 * 완료 · 실패 · 미지원이면 멈춘다. POS 가 꺼져 있으면 몇 시간이고 기다릴 수 있어서 화면을 연 뒤 약 10분(120번)이 지나면 멈춘다 (다시 들어오면 새로 읽는다)
 */
const POS_SYNC_POLL_LIMIT = 120
export function useCouponPosSync(couponId) {
  const scope = useCouponAgentScope()
  return useQuery({
    queryKey: [...scope.root, 'pos-sync', String(couponId)],
    queryFn: ({ signal }) => couponHttp.getPosSync(scope.storeId, couponId, { signal }),
    enabled: scope.ready && Boolean(couponId),
    retry: false,
    refetchOnWindowFocus: false,
    refetchInterval: (query) => {
      const data = query.state.data
      if (query.state.status === 'error' || !data || query.state.dataUpdateCount >= POS_SYNC_POLL_LIMIT) return false
      return ['PENDING', 'CHECKING'].includes(data.posSyncStatus) ? 5000 : false
    },
  })
}

/** POS 등록 재시도 (FAILED 만). 성공하면 응답으로 결과 캐시를 바꾸고 쿠폰 조회를 다시 읽는다 */
export function useRetryPosSync(couponId) {
  const scope = useCouponAgentScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: () => couponHttp.retryPosSync(scope.storeId, couponId),
    onSuccess: (result) => client.setQueryData([...scope.root, 'pos-sync', String(couponId)], result),
    onSettled: () => { client.invalidateQueries({ queryKey: couponReadScopeKey(scope) }) },
  })
}

/** 쿠폰 운영 설정 (UF-07 1단계). 화면에 들어올 때마다 새로 읽는다 */
export function useCouponSettings() {
  const scope = useCouponAgentScope()
  return useQuery({
    queryKey: [...scope.root, 'settings'],
    queryFn: ({ signal }) => couponHttp.getSettings(scope.storeId, { signal }),
    enabled: scope.ready,
    staleTime: 0,
    retry: false,
  })
}

/** 운영 설정 저장 (통째로 바꾼다). 성공하면 저장 결과를 캐시에 넣는다. 다음 AI 추천부터 쓰이므로 추천 목록은 그대로 둔다 */
export function useSaveCouponSettings() {
  const scope = useCouponAgentScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: (settings) => couponHttp.saveSettings(scope.storeId, settings),
    onSuccess: (saved) => client.setQueryData([...scope.root, 'settings'], saved),
  })
}

/** 결정 전 쿠폰 추천 (승인 대기 · 보완 필요 · 보류). 서버 정렬 그대로 */
export function useCouponSuggestions() {
  const scope = useCouponAgentScope()
  return useQuery({
    queryKey: [...scope.root, 'suggestions', 'open'],
    queryFn: ({ signal }) => couponHttp.getSuggestions(scope.storeId, { statuses: OPEN_STATUSES }, { signal }),
    enabled: scope.ready,
    staleTime: 30000,
    retry: false,
  })
}

/** 승인 대기(PENDING) 추천 — 헤더 프로모션 아이콘 숫자. 로그인 · 매장 선택 전이거나 조회에 실패하면 빈 목록 */
export function usePendingPromotions() {
  const { data } = useCouponSuggestions()
  return (data?.content ?? []).filter((suggestion) => suggestion.status === 'PENDING')
}

/** 추천 한 버전. 결정 · 다른 화면의 변경이 바로 보이게 열 때마다 새로 읽는다 */
export function useCouponSuggestion(suggestionId) {
  const scope = useCouponAgentScope()
  return useQuery({
    queryKey: [...scope.root, 'suggestion', String(suggestionId)],
    queryFn: ({ signal }) => couponHttp.getSuggestion(scope.storeId, suggestionId, { signal }),
    enabled: scope.ready && Boolean(suggestionId),
    staleTime: 0,
    retry: false,
  })
}

/**
 * AI 작업 하나를 시작하고 끝날 때까지 2초마다 조회한다 (추천 받기 · 다시 추천 요청이 같이 쓴다).
 * 끝난 상태로 바뀌는 순간 한 번만 추천 목록 · 추천 한 건을 다시 읽는다. 상태 · 단계는 서버 값 그대로 쓴다.
 * 작업 번호를 기기에 남겨 화면을 떠나도 끝나면 AI 도우미가 알린다 (AiJobAlerts). resume 이면 다시 들어왔을 때 진행을 이어서 보여 준다.
 * findRunning 이면 처음 열릴 때 서버의 진행 중 작업(#573, suggestionId 가 있으면 그 추천의 다시 추천 · 없으면 새 추천)을 한 번 읽고, 알고 있는 작업이 없으면 그 작업을 이어서 조회한다
 * (다른 기기에서 시작했거나 기기 기록이 없어도). 이어 받은 작업은 화면이 열린 동안 계속 기억한다 (다시 읽어 null 이 와도 결과가 사라지지 않게).
 */
function useCouponJob(startJob, { resume = false, findRunning = false, suggestionId = null } = {}) {
  const scope = useCouponAgentScope()
  const client = useQueryClient()
  const jobScope = aiJobScope(scope.memberId, scope.storeId)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  const [jobId, setJobId] = useState(() => (resume ? savedJobId(useAiJobNoticeStore.getState(), jobScope, 'COUPON') : null))
  // 사장님이 시작 · 초기화하면 서버가 알려 준 예전 작업을 다시 쓰지 않는다
  const [touched, setTouched] = useState(false)
  const [resumedJobId, setResumedJobId] = useState(null)
  const running = useQuery({
    queryKey: [...scope.root, 'running-job', suggestionId == null ? 'new' : String(suggestionId)],
    queryFn: ({ signal }) => couponHttp.getRunningJob(scope.storeId, { signal, suggestionId }),
    enabled: scope.ready && findRunning && !touched && !jobId,
    gcTime: 0,
    staleTime: 0,
    refetchOnWindowFocus: false,
    retry: false,
  })
  // 이 화면에서 새로 읽은 값만 쓴다 (예전에 읽어 둔 값이면 이미 끝난 작업일 수 있다)
  const runningJobId = running.isFetchedAfterMount ? running.data?.runningJob?.jobId ?? null : null
  if (!jobId && !touched && runningJobId) {
    setJobId(runningJobId)
    setResumedJobId(runningJobId)
  }
  // 이어 받은 작업도 기기에 남겨, 화면을 떠나도 끝나면 AI 도우미가 알린다
  useEffect(() => {
    if (resumedJobId) rememberJob(jobScope, 'COUPON', resumedJobId)
  }, [resumedJobId, jobScope, rememberJob])
  const start = useMutation({
    mutationFn: (args) => startJob(scope.storeId, args),
    onSuccess: (job) => { setJobId(job.jobId); rememberJob(jobScope, 'COUPON', job.jobId) },
  })
  const job = useQuery({
    queryKey: [...scope.root, 'agent-job', jobId],
    queryFn: async ({ signal }) => {
      const before = client.getQueryData([...scope.root, 'agent-job', jobId])
      const data = await couponHttp.getAgentJob(scope.storeId, jobId, { signal })
      if (JOB_FINISHED.includes(data.status) && !JOB_FINISHED.includes(before?.status)) {
        client.invalidateQueries({ queryKey: [...scope.root, 'suggestions'] })
        client.invalidateQueries({ queryKey: [...scope.root, 'suggestion'] })   // 기준 제안이 대체됨(SUPERSEDED)으로 바뀐다
      }
      return data
    },
    enabled: scope.ready && Boolean(jobId),
    refetchOnWindowFocus: false,
    refetchInterval: pollAgentJob(),
  })
  return {
    job: job.data,
    error: start.error ?? job.error,
    starting: start.isPending,
    running: start.isPending || (Boolean(jobId) && !job.isError && !JOB_FINISHED.includes(job.data?.status ?? 'PENDING')),
    suggestionId: job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null,
    start: (args) => { setTouched(true); setJobId(null); start.mutate(args) },
    reset: () => { setTouched(true); setJobId(null); start.reset() },
  }
}

/**
 * AI 쿠폰 추천 작업 (POST …/coupons/suggestion-jobs). 새 추천 작업이 진행 중이면 서버가 그 작업을 돌려준다 (200).
 * 새 추천은 기존 추천을 대체하지 않고 따로 쌓인다. 다시 들어오면 진행 중인 새 추천 작업을 이어서 보여 준다.
 */
export const useCouponSuggest = () => useCouponJob((storeId) => couponHttp.startSuggestion(storeId), { resume: true, findRunning: true })

/**
 * 다시 추천 요청 (POST …/coupons/suggestions/{id}/regenerations, #195). 사장님 요청 문구로 같은 업무의 새 버전을 만든다.
 * 같은 업무로 AI 작업이 돌고 있으면 서버가 409(COUPON_SUGGESTION_JOB_RUNNING)로 막는다 (요청 문구를 버리지 않게).
 * findRunning: 이 추천이 아직 다시 추천받을 수 있을 때만 이 추천의 업무로 도는 작업을 찾는다 (다른 추천 · 새 추천 작업은 보이지 않는다)
 */
export const useCouponRegenerate = (suggestionId, { findRunning = false } = {}) =>
  useCouponJob((storeId, wish) => couponHttp.regenerate(storeId, suggestionId, wish), { findRunning, suggestionId })

/**
 * 조건 직접 수정 (POST …/coupons/suggestions/{id}/edits, #194). 통과하면 새 버전(OWNER_EDITED)을 돌려준다.
 * onSaved(새 버전)를 **다시 읽기 전에** 부른다: 고친 추천을 다시 읽으면 SUPERSEDED 가 되어 폼이 사라지므로,
 * 이동이 폼의 콜백에 묶여 있으면 저장은 됐는데 이동하지 못한다 (#266 리뷰). 다시 읽기는 기다리지 않는다.
 * 검증 실패(422)는 저장되지 않으므로 다시 읽지 않는다.
 */
export function useCouponEdit(suggestionId, { onSaved } = {}) {
  const scope = useCouponAgentScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ condition, changeReason }) => couponHttp.editSuggestion(scope.storeId, suggestionId, { condition, changeReason }),
    onSuccess: (saved) => { onSaved?.(saved) },
    onSettled: (_data, error) => { if (error?.status !== 422) client.invalidateQueries({ queryKey: scope.root }) },
  })
}

/**
 * 승인 · 보류 · 반려 (POST …/coupons/suggestions/{id}/decisions). 같은 결정을 다시 보내면 서버가 처음 결과를 돌려준다.
 * 성공하면 이 추천 · 추천 목록 · 쿠폰 조회(승인하면 쿠폰이 생긴다)를 다시 읽는다. 다른 매장 · 로그인으로 바뀐 뒤의 응답은 캐시에 넣지 않는다.
 */
export function useCouponDecision(suggestionId) {
  const scope = useCouponAgentScope()
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ decision, reason }) => couponHttp.decide(scope.storeId, suggestionId, { decision, reason }),
    onSettled: () => Promise.all([
      client.invalidateQueries({ queryKey: scope.root }),
      client.invalidateQueries({ queryKey: couponReadScopeKey(scope) }),
    ]),
  })
}

export function usePromotions(params) {
  return useQuery(promotionsQueryOptions(couponApi, useCouponReadScope(), params))
}

export function useCouponCalendar(range) {
  const scope = useCouponReadScope()
  return useQuery({
    ...promotionsQueryOptions(couponApi, scope, range),
    queryKey: [...couponReadScopeKey(scope), 'calendar', range.from, range.to],
    queryFn: ({ signal }) => getCalendarCoupons(scope.storeId, range, { signal }),
    staleTime: 60_000,
    refetchOnWindowFocus: false,
  })
}

export function useCouponManagement(couponId) {
  const scope = useCouponReadScope()
  return useQuery({ queryKey: [...couponReadScopeKey(scope), 'management', String(couponId)], queryFn: ({ signal }) => couponHttp.getManagement(scope.storeId, couponId, { signal }), enabled: Boolean(scope.memberId && scope.storeId && couponId), retry: false })
}

export function useReviseCoupon(couponId) {
  const scope = useCouponReadScope()
  const client = useQueryClient()
  return useMutation({ mutationFn: ({ body, key }) => couponHttp.reviseCoupon(scope.storeId, couponId, body, key), onSettled: () => client.invalidateQueries({ queryKey: couponReadScopeKey(scope) }) })
}

export function useCancelCoupon(couponId) {
  const scope = useCouponReadScope()
  const client = useQueryClient()
  return useMutation({ mutationFn: () => couponHttp.cancelCoupon(scope.storeId, couponId), onSettled: () => client.invalidateQueries({ queryKey: couponReadScopeKey(scope) }) })
}

export function usePromotionPerformance(couponId, range) {
  return useQuery(promotionPerformanceQueryOptions(couponApi, useCouponReadScope(), couponId, range))
}

export function usePromotionRedemptions(couponId, range, page) {
  return useQuery(promotionRedemptionsQueryOptions(couponApi, useCouponReadScope(), couponId, range, page))
}
