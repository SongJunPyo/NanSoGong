import { todayDateKey } from '../../utils/format.js'
import { won } from '../../lib/format.js'

export const COUPON_PREVIEW_NOTICE = '화면 시연 · 실제 고객 발송과 POS 등록은 하지 않아요.'
export const COUPON_VALID_DAYS = [{ value: 7, label: '7일' }, { value: 14, label: '14일' }, { value: 30, label: '30일' }, { value: 1, label: '당일' }]

export function initialCouponDraft() {
  return { title: '사장님이 보낸 쿠폰 도착', content: '감사의 마음을 담아, 쿠폰을 드려요.\n가벼운 마음으로 매장에 들러주세요!💝', buttonUrl: '', reward: 'DISCOUNT', discountType: 'RATE', discountValue: '10', giftName: '', minimumOrder: '', scope: 'ORDER', menuIds: [], validDays: 30 }
}

export function couponExpiry(date, days) {
  const at = new Date(`${date}T00:00:00Z`)
  at.setUTCDate(at.getUTCDate() + Number(days) - 1)
  return at.toISOString().slice(0, 10)
}

export function couponRewardText(draft, menuNames = []) {
  if (draft.reward === 'GIFT') return `${draft.giftName.trim() || '선택한 상품'} 증정`
  return `${draft.scope === 'ORDER' ? '총 주문 금액' : menuNames.join('·') || '선택한 상품'} ${draft.discountType === 'RATE' ? `${draft.discountValue || '0'}%` : `${won(Number(draft.discountValue || 0))}원`} 할인`
}

export function couponDraftErrors(draft) {
  const errors = {}
  if (!draft.title.trim() || [...draft.title].length > 20) errors.title = '제목을 1~20자로 적어 주세요.'
  if (!draft.content.trim() || [...draft.content].length > 200) errors.content = '내용을 1~200자로 적어 주세요.'
  if (draft.buttonUrl.trim()) {
    try { if (!['https:', 'http:'].includes(new URL(draft.buttonUrl.trim()).protocol)) throw new Error() }
    catch { errors.buttonUrl = 'http 또는 https로 시작하는 매장 주소를 적어 주세요.' }
  }
  if (draft.reward === 'GIFT') {
    if (!draft.giftName.trim() || draft.giftName.trim().length > 100) errors.giftName = '증정할 상품을 100자 이내로 적어 주세요.'
  } else {
    const value = Number(draft.discountValue)
    if (draft.discountType === 'RATE' ? !/^\d+(\.\d{1,2})?$/.test(draft.discountValue) || value < 1 || value > 99 : !/^\d+$/.test(draft.discountValue) || !Number.isSafeInteger(value) || value < 1) errors.discountValue = draft.discountType === 'RATE' ? '할인율은 1~99%로 적어 주세요.' : '할인액은 1원 이상 정수로 적어 주세요.'
  }
  if (draft.minimumOrder && (!/^\d+$/.test(draft.minimumOrder) || !Number.isSafeInteger(Number(draft.minimumOrder)))) errors.minimumOrder = '최소 주문 금액은 0원 이상 정수로 적어 주세요.'
  if (draft.scope === 'MENU' && !draft.menuIds.length) errors.menuIds = '적용할 상품을 하나 이상 선택해 주세요.'
  if (!COUPON_VALID_DAYS.some((item) => item.value === draft.validDays)) errors.validDays = '유효기간을 선택해 주세요.'
  return errors
}

/** 실제 고객·요금 API가 없어 대상 수와 요금은 만들지 않는다. */
export function couponSendErrors(send, now = new Date()) {
  const errors = {}
  if (!['ALL', 'SOME'].includes(send.audience)) errors.audience = '발송 대상을 선택해 주세요.'
  if (!['NOW', 'LATER'].includes(send.schedule)) errors.sendAt = '발송 시점을 선택해 주세요.'
  if (send.audience === 'SOME' && !send.audienceNote.trim()) errors.audienceNote = '보내고 싶은 고객 조건을 적어 주세요.'
  if (send.schedule === 'LATER') {
    const at = new Date(`${send.sendAt}+09:00`)
    if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(send.sendAt) || !Number.isFinite(at.getTime()) || todayDateKey(at) !== send.sendAt.slice(0, 10) || at <= now) errors.sendAt = '현재 시각 이후의 발송 날짜와 시간을 선택해 주세요.'
  }
  return errors
}

export const couponPreviewKey = ({ memberId, sessionEpoch, storeId }) => ['coupon', 'screen-preview', memberId, sessionEpoch, storeId]

export function createCouponPreview({ id, draft, send, menuNames, storeName, now = new Date() }) {
  if (Object.keys(couponDraftErrors(draft)).length || Object.keys(couponSendErrors(send, now)).length) throw new Error('입력 내용을 다시 확인해 주세요.')
  const sendAt = send.schedule === 'LATER' ? `${send.sendAt}:00+09:00` : now.toISOString()
  const validFrom = todayDateKey(new Date(sendAt))
  return { id, draft: { ...draft, menuIds: [...draft.menuIds] }, send: { ...send }, menuNames, storeName, sendAt, validFrom, validTo: couponExpiry(validFrom, draft.validDays), createdAt: now.toISOString(), screenPreview: true }
}

export function couponPreviewStatus(record, now = new Date()) {
  if (record.cancelledAt) return 'CANCELLED'
  if (new Date(record.sendAt) > now) return 'UPCOMING'
  return record.validTo < todayDateKey(now) ? 'ENDED' : 'RUNNING'
}

export const couponPreviewEditable = (record, now = new Date()) => Boolean(record && !['CANCELLED', 'ENDED'].includes(couponPreviewStatus(record, now)))

/** 시연 쿠폰의 변경은 원 발송 시점과 시작일을 보존한다. 실제 쿠폰 캐시는 바꾸지 않는다. */
export function updateCouponPreview(record, { draft, menuNames, now = new Date() }) {
  if (!couponPreviewEditable(record, now)) throw new Error('기간이 끝났거나 취소된 쿠폰은 수정할 수 없어요.')
  if (Object.keys(couponDraftErrors(draft)).length) throw new Error('입력 내용을 다시 확인해 주세요.')
  const validTo = couponExpiry(record.validFrom, draft.validDays)
  if (validTo < todayDateKey(now)) throw new Error('수정한 유효기간이 이미 지났어요. 유효기간을 다시 선택해 주세요.')
  return { ...record, draft: { ...draft, menuIds: [...draft.menuIds] }, menuNames: [...menuNames], validTo, updatedAt: now.toISOString() }
}

export function cancelCouponPreview(record, now = new Date()) {
  if (record.cancelledAt) return record
  if (!couponPreviewEditable(record, now)) throw new Error('기간이 끝난 쿠폰은 취소할 수 없어요.')
  return { ...record, cancelledAt: now.toISOString() }
}
