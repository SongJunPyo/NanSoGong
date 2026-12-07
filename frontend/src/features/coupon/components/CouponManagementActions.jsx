import { useState } from 'react'
import { Link } from 'react-router-dom'
import { couponPreviewEditable } from '../couponComposerModel'
import { useCouponPreviews } from '../useCouponPreviews'
import { useCancelCoupon } from '../queries'
import { todayDateKey } from '@/utils/format'
import { toast } from '@/components/ui/toast'

const ACTION = 'inline-flex min-h-11 items-center justify-center rounded-input border border-line px-4 text-caption font-bold focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40'

export default function CouponManagementActions({ record, item, onCancelled }) {
  const previews = useCouponPreviews()
  const cancellation = useCancelCoupon(item?.coupon.couponId)
  const [confirm, setConfirm] = useState(false)
  const [error, setError] = useState('')
  const editable = record ? couponPreviewEditable(record) : Boolean(item && (item.coupon.managementStatus ?? 'ACTIVE') === 'ACTIVE' && item.coupon.validTo >= todayDateKey())
  const editUrl = record ? `/benefits/create?previewId=${encodeURIComponent(record.id)}` : `/benefits/create?couponId=${item?.coupon.couponId}`
  const cancel = () => {
    if (item) {
      cancellation.mutate(undefined, { onSuccess: () => { setConfirm(false); toast('쿠폰을 취소했어요'); onCancelled?.() } })
      return
    }
    try { previews.cancel(record.id); setConfirm(false); setError('') }
    catch (cause) { setError(cause.message) }
  }
  return <section aria-label="쿠폰 수정 및 취소" className="space-y-3 border-t border-line pt-4">
    <div className="flex flex-wrap gap-2">
      {editable && !cancellation.isPending ? <Link to={editUrl} className={`${ACTION} bg-woori-deep text-white`}>쿠폰 수정</Link> : <button type="button" disabled className={ACTION}>쿠폰 수정</button>}
      <button type="button" disabled={!editable || cancellation.isPending} onClick={() => setConfirm(true)} className={`${ACTION} cursor-pointer text-danger`}>쿠폰 취소</button>
    </div>
    {record && <p className="text-caption leading-relaxed text-ink-sub">{record.cancelledAt ? '취소된 화면 시연 쿠폰이에요. 실제 발송·POS에는 영향을 주지 않아요.' : '수정·취소는 이 로그인 세션의 화면 시연 기록에만 반영돼요.'}</p>}
    {confirm && editable && <div className="space-y-2 rounded-input bg-warning-bg p-3"><p className="text-caption font-bold text-ink">{record ? '이 시연 쿠폰을 취소할까요?' : '이 쿠폰을 취소할까요?'}</p>{item && <p className="text-caption text-ink-sub">취소하면 POS에서 새로 적용할 수 없어요. 이미 적용 중인 주문과 사용 이력은 남아요.</p>}<div className="flex gap-2"><button type="button" disabled={cancellation.isPending} className={`${ACTION} cursor-pointer bg-white text-danger`} onClick={cancel}>{cancellation.isPending ? '취소 중…' : '취소 확인'}</button><button type="button" disabled={cancellation.isPending} className={`${ACTION} cursor-pointer bg-white`} onClick={() => setConfirm(false)}>돌아가기</button></div></div>}
    {(error || cancellation.error) && <p role="alert" className="text-caption text-danger">{error || cancellation.error.message}</p>}
  </section>
}
