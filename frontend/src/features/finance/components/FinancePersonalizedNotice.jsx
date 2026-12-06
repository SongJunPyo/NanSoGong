import { ChevronRight, Sparkles } from 'lucide-react'
import { formatCalendarDate, formatCashflowAmount } from '@/utils/format'
import { financeDemoOutlook } from '../financeDemo'

// 목업의 선택 계좌·예정액에만 근거한 안내다. AI 호출·상품 심사·알림 발송은 하지 않는다.
export default function FinancePersonalizedNotice({ today, balance, overrides, includedIds, onOpen }) {
  if (!includedIds.length) return null
  const { lowest, firstShortage, next, benefitAmount } = financeDemoOutlook(today, balance, overrides, includedIds)
  return <section aria-labelledby="funds-personalized-title" className="rounded-card bg-woori-tint p-4">
    <h3 id="funds-personalized-title" className="mb-3 flex items-center gap-1.5 text-label font-bold text-ink"><Sparkles size={17} className="text-woori-blue" aria-hidden="true" />맞춤 자금 알림</h3>
    <div role="status" className="text-[13px] leading-relaxed text-ink">
      {firstShortage ? <><p className="font-bold text-danger">{formatCalendarDate(firstShortage)}부터 예정 잔액이 부족해요</p><p className="mt-1">30일 내 최저 예상 잔액 {formatCashflowAmount(lowest)}. 입출금 일정을 확인하고 정책자금·대출 안내도 살펴보세요.</p><NoticeAction onClick={() => onOpen({ kind: 'support' })}>정책자금·대출 안내</NoticeAction></>
        : next ? <><p className="font-bold">{formatCalendarDate(next.date)}, {formatCashflowAmount(next.amount)} 결제 예정이에요</p><p className="mt-1 text-ink-sub">{next.name} · 현재 잔액 {formatCashflowAmount(balance)}으로 향후 30일 예정 지출을 감당할 수 있어요.</p><NoticeAction onClick={() => onOpen({ kind: 'day', date: next.date })}>예정 내역 확인</NoticeAction></>
          : <p>향후 30일 예정 지출이 없어요.</p>}
    </div>
    {benefitAmount > 0 && <div className="mt-3 border-t border-woori-blue/10 pt-3 text-[13px] leading-relaxed"><p className="font-semibold text-ink">원재료·공과금 지출 {formatCashflowAmount(benefitAmount)}</p><p className="mt-1 text-ink-sub">앞으로 30일 지출 항목에 맞는 사업자 카드 혜택을 확인해 보세요.</p><NoticeAction onClick={() => onOpen({ kind: 'card' })}>지출에 맞는 카드 혜택</NoticeAction></div>}
  </section>
}

function NoticeAction({ onClick, children }) {
  return <button type="button" onClick={onClick} className="mt-1 inline-flex min-h-8 items-center gap-1 rounded-lg text-[12px] font-bold text-woori-deep hover:underline focus-visible:outline-2 focus-visible:outline-woori-blue">{children}<ChevronRight size={14} aria-hidden="true" /></button>
}
