import { request } from './client.js'
import { createCouponApi } from './coupon-server.js'

export const couponApi = createCouponApi(request)
export const { getPromotions, getPromotionPerformance, getPromotionRedemptions } = couponApi
