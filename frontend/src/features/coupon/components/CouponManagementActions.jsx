import { useState } from 'react'
import { Link } from 'react-router-dom'
import { couponPreviewEditable } from '../couponComposerModel'
import { useCouponPreviews } from '../useCouponPreviews'

const ACTION = 'inline-flex min-h-11 items-center justify-center rounded-input border border-line px-4 text-caption font-bold focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40'

export default function CouponManagementActions({ record }) {
  const previews = useCouponPreviews()
  const [confirm, setConfirm] = useState(false)
  const [error, setError] = useState('')
  const editable = couponPreviewEditable(record)
  const cancel = () => {
    try { previews.cancel(record.id); setConfirm(false); setError('') }
    catch (cause) { setError(cause.message) }
  }
  return <section aria-label="쿠폰 수정 및 취소" className="space-y-3 border-t border-line pt-4">
    <div className="flex flex-wrap gap-2">
      {editable ? <Link to={`/benefits/create?previewId=${encodeURIComponent(record.id)}`} className={`${ACTION} bg-woori-deep text-white`}>쿠폰 수정</Link> : <button type="button" disabled className={ACTION}>쿠폰 수정</button>}
      <button type="button" disabled={!editable} onClick={() => setConfirm(true)} className={`${ACTION} cursor-pointer text-danger`}>쿠폰 취소</button>
    </div>
    <p className="text-caption leading-relaxed text-ink-sub">{!record ? '실제 쿠폰의 수정·취소는 API 연결 준비 중이에요.' : record.cancelledAt ? '취소된 화면 시연 쿠폰이에요. 실제 발송·POS에는 영향을 주지 않아요.' : '수정·취소는 이 로그인 세션의 화면 시연 기록에만 반영돼요.'}</p>
    {confirm && editable && <div className="space-y-2 rounded-input bg-warning-bg p-3"><p className="text-caption font-bold text-ink">이 시연 쿠폰을 취소할까요?</p><div className="flex gap-2"><button type="button" className={`${ACTION} cursor-pointer bg-white text-danger`} onClick={cancel}>취소 확인</button><button type="button" className={`${ACTION} cursor-pointer bg-white`} onClick={() => setConfirm(false)}>돌아가기</button></div></div>}
    {error && <p role="alert" className="text-caption text-danger">{error}</p>}
  </section>
}
