import { useState } from 'react'
import { useAddHomeEvent } from '@/features/home/queries'
import { ButtonLoading } from '@/components/ui/loading'
import { formatCalendarDate } from '@/utils/format'

const KINDS = ['예약', '쿠폰', '입고 예정', '주변 행사', '시험·방학', '매장 휴무', '단체 주문', '기타']
const IMPACTS = ['손님 많아짐', '손님 줄어듦', '잘 모르겠음']

/** 기존 일정 입력을 복구한다. 서버 저장이 아닌 임시 보관임을 입력 전부터 안내한다. */
export default function HomeCalendarEventForm({ date, onDone, onCancel }) {
  const add = useAddHomeEvent()
  const [title, setTitle] = useState('')
  const [kind, setKind] = useState(null)
  const [impact, setImpact] = useState(null)
  const [startDate, setStartDate] = useState(date)
  const [endDate, setEndDate] = useState(date)
  const [tried, setTried] = useState(false)
  const invalidTitle = tried && !title.trim()
  const submit = (event) => {
    event.preventDefault()
    if (add.isPending) return
    setTried(true)
    if (!title.trim()) return
    add.mutate({ title, kind, impact, startDate, endDate }, { onSuccess: onDone })
  }
  const chip = (active) => `min-h-8 rounded-chip px-2.5 py-1 text-[12px] ${active ? 'bg-woori-deep font-bold text-white' : 'bg-white text-ink-sub'}`
  return (
    <form onSubmit={submit} className="flex h-full min-h-0 flex-col gap-2 rounded-card border border-woori-blue/30 bg-woori-tint/50 p-3">
      <div className="min-h-0 flex-1 space-y-2 overflow-y-auto overscroll-contain">
        <h3 className="text-label font-bold text-ink">{formatCalendarDate(date)} 일정 추가</h3>
        <p className="text-[11px] leading-snug text-ink-sub">현재 로그인에만 임시 보관됩니다. 새로고침하면 초기화되며 서버에는 저장되지 않습니다.</p>
        <label className="block text-[12px] font-medium text-ink" htmlFor="day-event-title">일정 이름</label>
        <input id="day-event-title" value={title} onChange={(event) => setTitle(event.target.value)} maxLength={100} placeholder="예: 단체 주문 30잔" aria-invalid={invalidTitle || undefined} aria-describedby={invalidTitle ? 'calendar-title-error' : undefined} className="h-9 w-full rounded-input bg-white px-3 text-label outline-none focus:ring-2 focus:ring-woori-blue" />
        {invalidTitle && <p id="calendar-title-error" role="alert" className="text-caption text-danger">일정 이름을 입력해 주세요.</p>}
        <div className="grid grid-cols-2 gap-2">
          <label className="min-w-0 text-caption text-ink-sub">시작일<input type="date" aria-label="일정 시작일" value={startDate} onChange={(event) => setStartDate(event.target.value)} required className="mt-1 h-9 w-full min-w-0 rounded-input bg-white px-2 text-label text-ink" /></label>
          <label className="min-w-0 text-caption text-ink-sub">종료일<input type="date" aria-label="일정 종료일" value={endDate} min={startDate} onChange={(event) => setEndDate(event.target.value)} required className="mt-1 h-9 w-full min-w-0 rounded-input bg-white px-2 text-label text-ink" /></label>
        </div>
        <fieldset><legend className="mb-1 text-caption text-ink-sub">종류 (선택)</legend><div className="flex flex-wrap gap-1">{KINDS.map((value) => <button type="button" key={value} aria-pressed={kind === value} onClick={() => setKind(value)} className={chip(kind === value)}>{value}</button>)}</div></fieldset>
        <fieldset><legend className="mb-1 text-caption text-ink-sub">예상 영향 (선택)</legend><div className="flex flex-wrap gap-1">{IMPACTS.map((value) => <button type="button" key={value} aria-pressed={impact === value} onClick={() => setImpact(value)} className={chip(impact === value)}>{value}</button>)}</div></fieldset>
        {add.error && <p role="alert" className="text-caption text-danger">{add.error.message}</p>}
      </div>
      <div className="flex shrink-0 justify-end gap-2 pt-2"><button type="button" onClick={onCancel} disabled={add.isPending} className="min-h-8 rounded-lg px-3 text-[12px] text-ink-sub">취소</button><ButtonLoading full={false} className="h-8! rounded-lg! px-3! text-[12px]!" type="submit" loading={add.isPending} loadingText="추가 중이에요">일정 추가</ButtonLoading></div>
    </form>
  )
}
