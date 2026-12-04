import { Ticket, Sparkles } from 'lucide-react'
import { couponRewardText } from '../couponComposerModel'
import { formatCalendarDate } from '@/utils/format'

export default function CouponPreview({ draft, storeName, menuNames = [], validTo }) {
  return <article aria-label="쿠폰 미리보기" className="overflow-hidden rounded-card border border-line bg-white shadow-sm">
    <div className="flex min-h-36 items-center justify-between gap-3 bg-linear-to-br from-rose-50 to-pink-100/70 p-5 sm:min-h-44 sm:p-6">
      <h3 className="max-w-[65%] break-words text-xl leading-relaxed font-bold text-ink sm:text-2xl">{draft.title || '쿠폰 제목을 적어 주세요'}</h3>
      <div aria-hidden="true" className="relative shrink-0 -rotate-12 rounded-2xl bg-linear-to-br from-pink-200 via-pink-300 to-rose-400 px-4 py-3 text-pink-600 shadow-lg shadow-pink-200/60"><Ticket size={66} strokeWidth={1.3} /><Sparkles size={24} className="absolute top-1/2 left-1/2 -translate-1/2 fill-pink-500 text-pink-500" /></div>
    </div>
    <div className="space-y-5 p-5 text-[14px] leading-relaxed text-ink-sub sm:p-6 sm:text-label">
      <p className="break-words">[{storeName || '우리 매장'}] {draft.title || '쿠폰 도착'}</p>
      <p className="min-h-16 whitespace-pre-wrap break-words">{draft.content || '쿠폰 내용을 적으면 여기에 보여요.'}</p>
      <ul className="space-y-1"><li>🔴 {couponRewardText(draft, menuNames)}</li><li>🔴 {draft.validDays === 1 ? '발송 당일 사용' : `${draft.validDays}일 이내 사용`}{validTo && ` (~${formatCalendarDate(validTo)})`}</li>{Number(draft.minimumOrder) > 0 && <li>최소 주문 {Number(draft.minimumOrder).toLocaleString('ko-KR')}원 이상</li>}</ul>
      <p className="text-caption text-ink-sub">쿠폰의 이용 조건을 확인한 뒤 매장에서 사용해 주세요.</p>
      {draft.buttonUrl && /^https?:\/\//.test(draft.buttonUrl) ? <a href={draft.buttonUrl} target="_blank" rel="noopener noreferrer" className="flex min-h-11 items-center justify-center rounded-input bg-surface-muted px-3 font-bold text-ink-sub">매장 알아보기</a> : <div className="flex min-h-11 items-center justify-center rounded-input bg-surface-muted px-3 font-bold text-ink-sub">매장 알아보기</div>}
    </div>
  </article>
}
