import { useRef, useState } from 'react'
import { CalendarDays, ChevronLeft, ChevronRight } from 'lucide-react'
import { Button } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { formatSalesDate, salesDateRangeLabel } from '../analytics'
import { overviewAddDays, overviewRangeError, selectOverviewDate } from '../overviewModel'

export default function SalesOverviewDateRange({ range, today, onChange, minDate = '1900-01-01', maxDate = today, compact = false, standalone = false, fixedFrom }) {
  const [open, setOpen] = useState(false)
  const [selection, setSelection] = useState({ ...range, next: 'from' })
  const [month, setMonth] = useState(range.to.slice(0, 7))
  const trigger = useRef(null)
  const first = `${month}-01`
  const weekday = new Date(`${first}T00:00:00Z`).getUTCDay()
  const days = Array.from({ length: 42 }, (_, index) => overviewAddDays(first, index - weekday))
  const error = overviewRangeError(selection, maxDate) || (selection.from < minDate ? `${formatSalesDate(minDate)} 이후로 선택해 주세요.` : '')
  const label = range.from === range.to ? formatSalesDate(range.from, true) : `${formatSalesDate(range.from, true)} – ${formatSalesDate(range.to, range.from.slice(0, 4) !== range.to.slice(0, 4))}`
  const close = () => { setOpen(false); requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true })) }
  const shiftMonth = (step) => {
    const d = new Date(`${first}T00:00:00Z`)
    setMonth(new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + step, 1)).toISOString().slice(0, 7))
  }
  return <>
    <button ref={trigger} type="button" aria-haspopup="dialog" aria-label={`기간선택 ${label}`} title={label} onClick={() => { setSelection({ ...range, next: 'from' }); setMonth(range.to.slice(0, 7)); setOpen(true) }} className={`cursor-pointer transition-colors duration-150 hover:bg-woori-tint hover:text-woori-deep active:bg-woori-tint/70 focus-visible:bg-woori-tint inline-flex min-h-8 min-w-0 items-center gap-1 ${standalone ? 'rounded-xl' : 'rounded-l-xl'} border border-line bg-white px-1.5 text-[11px] font-bold text-ink sm:gap-2 sm:px-3 sm:text-label`}>
      <CalendarDays size={16} aria-hidden="true" className="size-3 shrink-0 sm:size-4" />{!compact && <span className="shrink-0">기간선택</span>}<span className="min-w-0 truncate text-left font-medium">{compact ? `${Number(range.from.slice(5, 7))}.${Number(range.from.slice(8))}–${Number(range.to.slice(5, 7))}.${Number(range.to.slice(8))}` : label}</span>
    </button>
    <Sheet open={open} onOpenChange={(next) => { if (!next) close() }} title="기간 선택" description="달력에서 시작일을 누른 뒤 종료일을 바로 눌러 주세요. 최대 366일까지 선택할 수 있어요."
      footer={<Button disabled={Boolean(error) || (!fixedFrom && selection.next === 'to')} onClick={() => { onChange({ from: selection.from, to: selection.to }); close() }}>확인</Button>}>
      <div className="flex flex-col gap-3 pb-3">
        <div className="flex items-center justify-between"><h3 className="text-h2 font-bold">{Number(month.slice(0, 4))}년 {Number(month.slice(5))}월</h3><div className="flex"><button type="button" aria-label="이전 달" disabled={month <= minDate.slice(0, 7)} onClick={() => shiftMonth(-1)} className="grid size-11 place-items-center rounded-lg hover:bg-surface-muted disabled:opacity-30"><ChevronLeft size={20} /></button><button type="button" aria-label="다음 달" disabled={month >= maxDate.slice(0, 7)} onClick={() => shiftMonth(1)} className="grid size-11 place-items-center rounded-lg hover:bg-surface-muted disabled:opacity-30"><ChevronRight size={20} /></button></div></div>
        <p aria-live="polite" className="text-caption font-bold text-woori-deep">{fixedFrom || selection.next === 'to' ? '종료일을 눌러 주세요' : '시작일 → 종료일 순서로 선택해요'} · {salesDateRangeLabel(selection)}</p>
        <div className="grid grid-cols-7" role="group" aria-label="조회 기간 달력">
          {['일', '월', '화', '수', '목', '금', '토'].map((day, index) => <span key={day} className={`py-2 text-center text-caption font-bold ${index === 0 ? 'text-danger' : 'text-ink-sub'}`}>{day}</span>)}
          {days.map((day) => {
            const edge = day === selection.from || day === selection.to
            const inside = day > selection.from && day < selection.to
            return <button key={day} type="button" disabled={day > maxDate || day < minDate || (fixedFrom && day < fixedFrom)} aria-label={`${day} ${fixedFrom || selection.next === 'to' ? '종료일' : '시작일'}로 선택`} aria-pressed={edge || inside} aria-current={day === today ? 'date' : undefined}
              onClick={() => setSelection(fixedFrom ? { from: fixedFrom, to: day, next: 'from' } : selectOverviewDate(selection, day))}
              className={`min-h-10 rounded-full text-label outline-offset-2 focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-30 ${edge ? 'bg-woori-blue font-bold text-white' : inside ? 'bg-woori-tint text-woori-deep' : day.startsWith(month) ? 'text-ink hover:bg-surface-muted' : 'text-ink-mute'}`}>{Number(day.slice(-2))}</button>
          })}
        </div>
        {error && <p role="alert" className="text-caption text-danger">{error}</p>}
      </div>
    </Sheet>
  </>
}
