import { request } from './client.js'
import { createCouponApi } from './coupon-server.js'

export const couponApi = createCouponApi(request)
export const { getPromotions, getPromotionPerformance, getPromotionRedemptions } = couponApi

/** 캘린더 범위에 겹치는 등록 쿠폰을 기존 목록 API의 10건 단위로 모두 읽는다. */
export async function getCalendarCoupons(storeId, range, { signal } = {}) {
  const readPage = (page) => couponApi.getPromotions(storeId, { ...range, page }, { signal })
  const first = await readPage(0)
  const { totalElements, totalPages } = first.coupons
  if (totalPages > 100) throw new Error('쿠폰이 너무 많아 한 번에 조회할 수 없어요.')
  const items = [...first.coupons.content]
  for (let page = 1; page < totalPages; page += 1) {
    const next = await readPage(page)
    if (next.coupons.totalElements !== totalElements || next.coupons.totalPages !== totalPages) throw new Error('조회 중 쿠폰 목록이 바뀌었어요. 다시 확인해 주세요.')
    items.push(...next.coupons.content)
  }
  if (items.length !== totalElements || new Set(items.map((item) => item.coupon.couponId)).size !== totalElements) throw new Error('쿠폰 목록을 모두 확인하지 못했어요. 다시 확인해 주세요.')
  return items
}
