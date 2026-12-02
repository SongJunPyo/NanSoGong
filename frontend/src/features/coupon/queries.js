import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import * as couponApi from '@/api/coupon'
import { couponApi as couponHttp } from '@/api/coupon'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { couponReadScopeKey, promotionsQueryOptions, promotionPerformanceQueryOptions, promotionRedemptionsQueryOptions } from './coupon-read-queries'
import { JOB_FINISHED, OPEN_STATUSES } from './promotionModel'
import * as mock from './mock'

// TODO 서버 API가 생기면 queryFn 을 api.js 함수로 바꾼다 (화면 코드는 그대로)
//   예) queryFn: () => getInventory(storeId)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
const useMockQuery = (key, data) => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: [...key, storeId], queryFn: async () => data, initialData: data })
}

/** POS 반영 결과(16-1 · 16-2) 화면만 쓰는 목업. POS 등록 실행(#227)이 생기면 서버 쿠폰 조회로 바꾼다 */
export const usePromotion = () => useMockQuery(['coupon', 'promotion'], mock.promotion)

export function useCouponReadScope() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const sessionEpoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return { memberId, sessionEpoch, storeId }
}

// ---- AI 쿠폰 추천 · 결정 (UF-07, #151 · #226) ----
// 캐시는 회원 · 세션 · 매장으로 나눈다. 다른 매장 · 이전 로그인의 추천을 보여 주지 않는다.

function useCouponAgentScope() {
  const scope = useCouponReadScope()
  return { ...scope, ready: Boolean(scope.memberId && scope.storeId), root: ['coupon', 'agent', scope.memberId, scope.sessionEpoch, scope.storeId] }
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
 * AI 쿠폰 추천 작업: 시작(POST …/coupons/suggestion-jobs) → 작업 진행을 2초마다 조회 → 끝나면 추천 목록을 다시 읽는다.
 * 같은 업무가 진행 중이면 서버가 그 작업을 돌려준다 (200). 상태 · 단계는 서버 값 그대로 쓴다.
 */
export function useCouponSuggest() {
  const scope = useCouponAgentScope()
  const client = useQueryClient()
  const [jobId, setJobId] = useState(null)
  const start = useMutation({
    mutationFn: () => couponHttp.startSuggestion(scope.storeId),
    onSuccess: (job) => setJobId(job.jobId),
  })
  const job = useQuery({
    queryKey: [...scope.root, 'agent-job', jobId],
    queryFn: async ({ signal }) => {
      const before = client.getQueryData([...scope.root, 'agent-job', jobId])
      const data = await couponHttp.getAgentJob(scope.storeId, jobId, { signal })
      // 끝난 상태로 바뀔 때 한 번만 목록을 다시 읽는다
      if (JOB_FINISHED.includes(data.status) && !JOB_FINISHED.includes(before?.status)) client.invalidateQueries({ queryKey: [...scope.root, 'suggestions'] })
      return data
    },
    enabled: scope.ready && Boolean(jobId),
    refetchOnWindowFocus: false,
    // 조회가 실패하면(403 · 404 · 네트워크) 더 묻지 않는다. 끝난 작업도 멈춘다
    refetchInterval: (query) => query.state.status === 'error' || JOB_FINISHED.includes(query.state.data?.status) ? false : 2000,
  })
  return {
    job: job.data,
    error: start.error ?? job.error,
    starting: start.isPending,
    running: start.isPending || (Boolean(jobId) && !job.isError && !JOB_FINISHED.includes(job.data?.status ?? 'PENDING')),
    suggestionId: job.data?.status === 'SUCCEEDED' ? job.data.suggestionId : null,
    start: () => { setJobId(null); start.mutate() },
    reset: () => { setJobId(null); start.reset() },
  }
}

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

export function usePromotionPerformance(couponId, range) {
  return useQuery(promotionPerformanceQueryOptions(couponApi, useCouponReadScope(), couponId, range))
}

export function usePromotionRedemptions(couponId, range, page) {
  return useQuery(promotionRedemptionsQueryOptions(couponApi, useCouponReadScope(), couponId, range, page))
}
