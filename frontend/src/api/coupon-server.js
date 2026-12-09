import { cashflowRangeError } from '../utils/cashflow.js'
import { storePath } from './store-path.js'
import { createAgentApi } from './agent-server.js'

export const COUPON_PAGE_SIZE = 10

/**
 * 쿠폰 HTTP 계약: AI 추천 시작 · 진행 · 결정 (#151 · #226) + 사용 현황 · 성과 조회 (#212).
 * 조회는 #212의 계약만 사용한다. 사용 한도나 발행 계획으로 실적을 만들어 채우지 않는다.
 */
export function createCouponApi(request) {
  const agentApi = createAgentApi(request)
  const path = (storeId, range, couponId) => {
    const store = storePath(storeId)
    const error = cashflowRangeError(range)
    if (error) throw new Error(error)
    const base = `${store}/coupons`
    return couponId == null ? base : `${base}/${encodeURIComponent(couponId)}`
  }
  const pageParams = (range, page, size) => {
    if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) throw new Error('조회 페이지를 확인해 주세요.')
    return new URLSearchParams({ from: range.from, to: range.to, page, size })
  }
  const store = storePath
  const id = (value, message) => {
    if (value == null || value === '') throw new Error(message)
    return encodeURIComponent(value)
  }
  return {
    getManagement: (storeId, couponId, { signal } = {}) => request(`${store(storeId)}/coupons/${id(couponId, '쿠폰을 선택해 주세요.')}/management`, { signal }),
    reviseCoupon: (storeId, couponId, body, key) => request(`${store(storeId)}/coupons/${id(couponId, '쿠폰을 선택해 주세요.')}/revisions`, { method: 'POST', headers: { 'Idempotency-Key': key }, body: JSON.stringify(body) }),
    cancelCoupon: (storeId, couponId) => request(`${store(storeId)}/coupons/${id(couponId, '쿠폰을 선택해 주세요.')}/cancellations`, { method: 'POST' }),
    // ---- 승인한 쿠폰의 POS 반영 (#227 · #393). 서버 작업이 1분마다 확인하고, POS 플러그인이 받아 가면 반영 완료 ----
    getPosSync: (storeId, couponId, { signal } = {}) =>
      request(`${store(storeId)}/coupons/${id(couponId, '조회할 쿠폰을 선택해 주세요.')}/pos-sync`, { signal }),
    /** 실패(FAILED)한 반영만 같은 요청으로 다시 확인한다 (202) */
    retryPosSync: (storeId, couponId) =>
      request(`${store(storeId)}/coupons/${id(couponId, '다시 보낼 쿠폰을 선택해 주세요.')}/sync-retries`, { method: 'POST' }),

    // ---- 쿠폰 운영 설정 (#149 · #163). 저장은 통째로 바꾼다 ----
    getSettings: (storeId, { signal } = {}) => request(`${store(storeId)}/coupons/settings`, { signal }),
    saveSettings: (storeId, settings) => request(`${store(storeId)}/coupons/settings`, { method: 'PUT', body: JSON.stringify(settings) }),

    // ---- AI 쿠폰 추천 · 결정 (#151 · #226). 진행 · 결과는 공통 AI 작업 · 제안 조회로 읽는다 ----
    startSuggestion: (storeId) => request(`${store(storeId)}/coupons/suggestion-jobs`, { method: 'POST' }),
    /** 진행 중인 추천 작업 (#573): { runningJob }, 없으면 null. suggestionId 가 없으면 새 추천, 있으면 그 추천의 다시 추천 작업 */
    getRunningJob: (storeId, { signal, suggestionId } = {}) => request(`${store(storeId)}/coupons/suggestion-jobs/running-job${
      suggestionId == null ? '' : `?suggestionId=${id(suggestionId, '추천을 선택해 주세요.')}`}`, { signal }),
    getAgentJob: (storeId, jobId, { signal } = {}) => agentApi.getJob(storeId, jobId, { signal, missing: '조회할 작업이 없어요.' }),
    /** 쿠폰 추천 목록 (서버 정렬 그대로). statuses 를 비우면 대체된 옛 버전만 빼고 모두 */
    getSuggestions: (storeId, { statuses = [], size = 20 } = {}, { signal } = {}) => {
      const params = new URLSearchParams({ type: 'COUPON', page: 0, size })
      statuses.forEach((status) => params.append('status', status))
      return agentApi.getSuggestions(storeId, params, { signal })
    },
    getSuggestion: (storeId, suggestionId, { signal } = {}) =>
      agentApi.getSuggestion(storeId, suggestionId, { signal, missing: '조회할 추천을 선택해 주세요.' }),
    /** 다시 추천 요청 (#195): 바꾸고 싶은 점 1 ~ 300자. 새 AI 작업(202)을 돌려준다 */
    regenerate: (storeId, suggestionId, wish) => {
      const text = wish?.trim() ?? ''
      if (!text) throw new Error('바꾸고 싶은 점을 적어 주세요.')
      if (text.length > 300) throw new Error('바꾸고 싶은 점은 300자까지 적을 수 있어요.')
      return request(`${store(storeId)}/coupons/suggestions/${id(suggestionId, '다시 추천받을 추천을 선택해 주세요.')}/regenerations`,
        { method: 'POST', body: JSON.stringify({ request: text }) })
    },
    /**
     * 조건 직접 수정 (#194): 고친 조건 전체 + 수정 이유(선택, 500자). 통과하면 새 버전(201), 검증 실패는 422 (err.details.validation)
     */
    editSuggestion: (storeId, suggestionId, { condition, changeReason = null }) => {
      const text = changeReason?.trim() ? changeReason.trim() : null
      if (text && text.length > 500) throw new Error('수정 이유는 500자까지 적을 수 있어요.')
      return request(`${store(storeId)}/coupons/suggestions/${id(suggestionId, '고칠 추천을 선택해 주세요.')}/edits`,
        { method: 'POST', body: JSON.stringify({ condition, changeReason: text }) })
    },
    /** decision: APPROVED · ON_HOLD · REJECTED. reason 은 선택 (500자) */
    decide: (storeId, suggestionId, { decision, reason = null }) => {
      if (!['APPROVED', 'ON_HOLD', 'REJECTED'].includes(decision)) throw new Error('결정을 다시 선택해 주세요.')
      const text = reason?.trim() ? reason.trim() : null
      if (text && text.length > 500) throw new Error('이유는 500자까지 적을 수 있어요.')
      return request(`${store(storeId)}/coupons/suggestions/${id(suggestionId, '결정할 추천을 선택해 주세요.')}/decisions`,
        { method: 'POST', body: JSON.stringify({ decision, reason: text }) })
    },

    getPromotions: (storeId, { from, to, status = '', page = 0, size = COUPON_PAGE_SIZE }, { signal } = {}) => {
      const base = path(storeId, { from, to })
      const params = pageParams({ from, to }, page, size)
      if (status) {
        if (!['UPCOMING', 'RUNNING', 'ENDED'].includes(status)) throw new Error('쿠폰 상태를 다시 선택해 주세요.')
        params.set('status', status)
      }
      return request(`${base}?${params}`, { signal })
    },
    getPromotionPerformance: (storeId, couponId, range, { signal } = {}) => {
      if (!couponId) throw new Error('조회할 쿠폰을 선택해 주세요.')
      return request(`${path(storeId, range, couponId)}/performance?${new URLSearchParams({ from: range.from, to: range.to })}`, { signal })
    },
    getPromotionRedemptions: (storeId, couponId, range, { page = 0, size = COUPON_PAGE_SIZE, signal } = {}) => {
      if (!couponId) throw new Error('조회할 쿠폰을 선택해 주세요.')
      return request(`${path(storeId, range, couponId)}/redemptions?${pageParams(range, page, size)}`, { signal })
    },
  }
}
