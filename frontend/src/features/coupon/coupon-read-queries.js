import { cashflowRangeError } from '../../utils/cashflow.js'
import { COUPON_PAGE_SIZE } from '../../api/coupon-server.js'

export const couponReadScopeKey = ({ memberId, sessionEpoch, storeId }) => ['coupon', 'read', memberId, sessionEpoch, storeId]
const enabledFor = (scope, range) => Boolean(scope.memberId && scope.storeId && !cashflowRangeError(range))

export function promotionsQueryOptions(api, scope, params) {
  const { from, to, status = '', page = 0, size = COUPON_PAGE_SIZE } = params
  return {
    queryKey: [...couponReadScopeKey(scope), 'list', from, to, status, page, size],
    queryFn: ({ signal }) => api.getPromotions(scope.storeId, params, { signal }),
    enabled: enabledFor(scope, params),
    retry: false,
  }
}

export function promotionPerformanceQueryOptions(api, scope, couponId, range) {
  return {
    queryKey: [...couponReadScopeKey(scope), 'performance', couponId, range.from, range.to],
    queryFn: ({ signal }) => api.getPromotionPerformance(scope.storeId, couponId, range, { signal }),
    enabled: Boolean(enabledFor(scope, range) && couponId),
    retry: false,
  }
}

export function promotionRedemptionsQueryOptions(api, scope, couponId, range, page = 0) {
  return {
    queryKey: [...couponReadScopeKey(scope), 'redemptions', couponId, range.from, range.to, page, COUPON_PAGE_SIZE],
    queryFn: ({ signal }) => api.getPromotionRedemptions(scope.storeId, couponId, range, { page, signal }),
    enabled: Boolean(enabledFor(scope, range) && couponId),
    retry: false,
  }
}
