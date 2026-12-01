import { request } from './client.js'
import { createCouponApi } from './coupon-server.js'

export const { getPromotions, getPromotionPerformance, getPromotionRedemptions } = createCouponApi(request)
