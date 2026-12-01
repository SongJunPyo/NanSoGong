import { cashflowRangeError } from '../utils/cashflow.js'

export const COUPON_PAGE_SIZE = 10

/** #212의 조회 계약만 사용한다. 사용 한도나 발행 계획으로 실적을 만들어 채우지 않는다. */
export function createCouponApi(request) {
  const path = (storeId, range, couponId) => {
    if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
    const error = cashflowRangeError(range)
    if (error) throw new Error(error)
    const base = `/stores/${encodeURIComponent(storeId)}/coupons`
    return couponId == null ? base : `${base}/${encodeURIComponent(couponId)}`
  }
  const pageParams = (range, page, size) => {
    if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) throw new Error('조회 페이지를 확인해 주세요.')
    return new URLSearchParams({ from: range.from, to: range.to, page, size })
  }
  return {
    getPromotions: (storeId, { from, to, status = '', page = 0, size = COUPON_PAGE_SIZE }, { signal } = {}) => {
      const base = path(storeId, { from, to })
      const params = pageParams({ from, to }, page, size)
      if (status) {
        if (!['UPCOMING', 'RUNNING', 'ENDED'].includes(status)) throw new Error('혜택 상태를 다시 선택해 주세요.')
        params.set('status', status)
      }
      return request(`${base}?${params}`, { signal })
    },
    getPromotionPerformance: (storeId, couponId, range, { signal } = {}) => {
      if (!couponId) throw new Error('조회할 혜택을 선택해 주세요.')
      return request(`${path(storeId, range, couponId)}/performance?${new URLSearchParams({ from: range.from, to: range.to })}`, { signal })
    },
    getPromotionRedemptions: (storeId, couponId, range, { page = 0, size = COUPON_PAGE_SIZE, signal } = {}) => {
      if (!couponId) throw new Error('조회할 혜택을 선택해 주세요.')
      return request(`${path(storeId, range, couponId)}/redemptions?${pageParams(range, page, size)}`, { signal })
    },
  }
}
