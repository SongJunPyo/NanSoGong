import { Check } from 'lucide-react'
import { todayDateKey } from '@/utils/format'
import { CouponChoices as Choices, CouponField as Field, COUPON_INPUT as INPUT } from './CouponComposerFields'

export default function CouponSendFields({ send, change, errors }) {
  return <>
    <Field label="발송 대상" required error={errors.audienceNote}><Choices label="발송 대상" items={[{ value: 'ALL', label: '전체 고객' }, { value: 'SOME', label: '일부만' }]} value={send.audience} onChange={(v) => change('audience', v)} />{send.audience === 'SOME' && <input aria-label="발송 대상 조건" className={INPUT} maxLength={100} placeholder="예: 최근 방문한 단골 고객" value={send.audienceNote} onChange={(e) => change('audienceNote', e.target.value)} />}</Field>
    <div className="flex items-center justify-between gap-3 rounded-card bg-woori-tint p-4"><div><p className="font-bold text-woori-deep">고객 발송 미리보기</p><p className="mt-1 text-caption text-ink-sub">실제 대상 고객 수·발송 요금은 연동 후 확인할 수 있어요.</p></div><Check size={24} className="shrink-0 text-woori-blue" aria-hidden="true" /></div>
    <Field label="발송 날짜" required error={errors.sendAt}><Choices label="발송 시점" items={[{ value: 'NOW', label: '지금 보내기' }, { value: 'LATER', label: '예약 발송' }]} value={send.schedule} onChange={(v) => change('schedule', v)} />{send.schedule === 'LATER' && <input aria-label="예약 발송 날짜와 시간" type="datetime-local" min={`${todayDateKey()}T00:00`} value={send.sendAt} onChange={(e) => change('sendAt', e.target.value)} className={INPUT} />}<p className="text-caption text-ink-sub">한국 시간 기준이에요.</p></Field>
    <div className="space-y-2 border-t border-line pt-4 text-caption text-ink-sub"><p className="font-bold text-ink">발송 전 확인해 주세요</p><p>대상 · 발송일 · 쿠폰 내용을 확인해 주세요. 이 화면에서는 실제 고객을 조회하거나 발송 요금을 청구하지 않아요.</p></div>
  </>
}
