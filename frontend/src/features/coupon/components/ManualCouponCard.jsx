import { useId, useRef, useState } from 'react'
import { Plus, TicketPlus, X } from 'lucide-react'
import { Button, Card, H2, P } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { SegmentedControl } from '@/components/ui/segmented-control'
import { useMenus } from '@/features/menu/queries'
import { DAYS, MAX_MENUS, MAX_TIME_RANGES } from '@/features/coupon/promotionEditModel'
import { won } from '@/lib/format'

const INPUT = 'h-12 w-full min-w-0 rounded-input bg-surface-muted px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue'
const choice = (selected) => `min-h-11 cursor-pointer rounded-chip px-3 py-2 text-caption ${selected ? 'bg-woori-deep font-bold text-white' : 'bg-surface-muted text-ink-sub hover:bg-woori-tint'} focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40`

/** 신규 쿠폰 등록 API 전까지 입력·미리보기만 제공한다. 저장·승인·AI 작업을 요청하지 않는다. */
export default function ManualCouponCard() {
  const [open, setOpen] = useState(false)
  const trigger = useRef(null)
  const changeOpen = (next) => {
    setOpen(next)
    if (!next) requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true }))
  }
  return <>
    <Card tone="line">
      <div className="flex items-center gap-2"><TicketPlus size={18} aria-hidden="true" className="text-woori-blue" /><H2>사장님 직접 등록 쿠폰</H2></div>
      <P tone="mute" small>원하는 메뉴와 할인 조건을 직접 정해 쿠폰을 만들어 보세요.</P>
      <Button variant="outline" onClick={(event) => { trigger.current = event.currentTarget; setOpen(true) }}>쿠폰 직접 등록</Button>
    </Card>
    <Sheet open={open} onOpenChange={changeOpen} title="쿠폰 직접 등록" description="메뉴·할인·운영 기간을 직접 정해 주세요.">
      {open && <ManualCouponForm />}
    </Sheet>
  </>
}

export function ManualCouponForm() {
  const menus = useMenus()
  const noticeId = useId()
  const [form, setForm] = useState({ name: '', menuIds: [], discountType: 'AMOUNT', discountValue: '', validFrom: '', validTo: '', daysOfWeek: [], timeRanges: [], issueQty: '', usageLimitQty: '' })
  const [preview, setPreview] = useState(false)
  const [error, setError] = useState('')
  const options = (menus.data ?? []).filter((menu) => menu.menuType === 'MENU' && !menu.deletedAt && menu.saleStatus !== 'INACTIVE')
  const selected = options.filter((menu) => form.menuIds.includes(menu.id))
  const ready = !menus.isError && selected.length > 0 && selected.length === form.menuIds.length
  const set = (key, value) => { setForm((current) => ({ ...current, [key]: value })); setPreview(false); setError('') }
  const toggle = (key, value) => set(key, form[key].includes(value) ? form[key].filter((item) => item !== value) : [...form[key], value])
  const changeTime = (index, key, value) => set('timeRanges', form.timeRanges.map((range, i) => i === index ? { ...range, [key]: value } : range))

  const showPreview = (event) => {
    event.preventDefault()
    if (!form.name.trim()) { setError('쿠폰 이름을 적어 주세요.'); return }
    if (form.timeRanges.some((range) => range.start >= range.end)) { setError('종료 시각은 시작 시각보다 늦어야 해요. 자정을 넘기면 시간대를 나눠 주세요.'); return }
    if (ready) setPreview(true)
  }

  return <form onSubmit={showPreview} aria-describedby={noticeId} className="flex flex-col gap-4 pb-3">
    <p id={noticeId} className="rounded-input bg-woori-tint p-3 text-caption leading-relaxed text-ink-sub">지금은 입력과 미리보기만 가능해요. 쿠폰 등록은 준비 중이며, 창을 닫으면 입력 내용이 사라져요.</p>
    <label className="flex flex-col gap-2 text-caption text-ink-sub">쿠폰 이름<input className={INPUT} required maxLength={100} value={form.name} onChange={(event) => set('name', event.target.value)} placeholder="예: 오후 아메리카노 500원 할인" /></label>
    <fieldset className="flex min-w-0 flex-col gap-2">
      <legend className="mb-2 text-caption text-ink-sub">적용 메뉴</legend>
      {menus.isPending && <p role="status" className="text-caption text-ink-sub">메뉴를 불러오고 있어요.</p>}
      {menus.isError && <div role="alert" className="text-caption text-danger">{menus.error.message}<button type="button" onClick={() => menus.refetch()} disabled={menus.isFetching} className="ml-2 min-h-11 font-bold text-woori-deep disabled:opacity-50">다시 조회</button></div>}
      {!menus.isPending && !menus.isError && !options.length && <p className="text-caption text-ink-sub">등록할 수 있는 판매 메뉴가 없어요.</p>}
      <div className="flex flex-wrap gap-2">{options.map((menu) => <button key={menu.id} type="button" aria-pressed={form.menuIds.includes(menu.id)} disabled={menus.isError || !form.menuIds.includes(menu.id) && form.menuIds.length >= MAX_MENUS} className={choice(form.menuIds.includes(menu.id))} onClick={() => toggle('menuIds', menu.id)}>{menu.name}</button>)}</div>
      <p className="text-[11px] text-ink-sub">하나 이상 선택해 주세요. 최대 {MAX_MENUS}개까지 고를 수 있어요.</p>
    </fieldset>
    <div className="flex flex-col gap-2">
      <SegmentedControl label="할인 방식" size="sm" value={form.discountType} onChange={(value) => set('discountType', value)} items={[{ value: 'AMOUNT', label: '금액(원)' }, { value: 'RATE', label: '비율(%)' }]} />
      <label className="flex items-center gap-2"><span className="sr-only">{form.discountType === 'RATE' ? '할인율' : '할인액'}</span><input type="number" inputMode={form.discountType === 'RATE' ? 'decimal' : 'numeric'} required min="1" max={form.discountType === 'RATE' ? 99 : Number.MAX_SAFE_INTEGER} step={form.discountType === 'RATE' ? '0.01' : '1'} className={INPUT} value={form.discountValue} onChange={(event) => set('discountValue', event.target.value)} /><span className="text-label text-ink-sub">{form.discountType === 'RATE' ? '%' : '원'}</span></label>
    </div>
    <div className="grid grid-cols-2 gap-2">
      <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">시작일<input type="date" required className={INPUT} value={form.validFrom} onChange={(event) => set('validFrom', event.target.value)} /></label>
      <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">종료일<input type="date" required min={form.validFrom || undefined} className={INPUT} value={form.validTo} onChange={(event) => set('validTo', event.target.value)} /></label>
    </div>
    <fieldset>
      <legend className="mb-2 text-caption text-ink-sub">이용 요일</legend>
      <div className="flex flex-wrap gap-1.5">{DAYS.map((day) => <button key={day.value} type="button" aria-pressed={form.daysOfWeek.includes(day.value)} onClick={() => toggle('daysOfWeek', day.value)} className={choice(form.daysOfWeek.includes(day.value))}>{day.label}</button>)}</div>
      <p className="mt-1 text-[11px] text-ink-sub">선택하지 않으면 매일 사용할 수 있어요.</p>
    </fieldset>
    <fieldset className="flex min-w-0 flex-col gap-2">
      <legend className="mb-2 text-caption text-ink-sub">이용 시간</legend>
      {form.timeRanges.map((range, index) => <div key={index} className="grid grid-cols-[minmax(0,1fr)_auto_minmax(0,1fr)_auto] items-center gap-1.5">
        <input type="time" required aria-label={`${index + 1}번째 시작 시각`} className={INPUT} value={range.start} onChange={(event) => changeTime(index, 'start', event.target.value)} />
        <span aria-hidden="true" className="text-ink-sub">~</span>
        <input type="time" required min={range.start || undefined} aria-label={`${index + 1}번째 종료 시각`} className={INPUT} value={range.end} onChange={(event) => changeTime(index, 'end', event.target.value)} />
        <button type="button" aria-label={`${index + 1}번째 시간대 삭제`} onClick={() => set('timeRanges', form.timeRanges.filter((_, i) => i !== index))} className="grid size-11 cursor-pointer place-items-center rounded-lg text-ink-sub hover:bg-surface-muted"><X size={18} aria-hidden="true" /></button>
      </div>)}
      {form.timeRanges.length < MAX_TIME_RANGES && <button type="button" onClick={() => set('timeRanges', [...form.timeRanges, { start: '', end: '' }])} className="inline-flex min-h-11 cursor-pointer items-center gap-1 self-start text-caption font-bold text-woori-deep"><Plus size={16} aria-hidden="true" />시간대 추가</button>}
      <p className="text-[11px] text-ink-sub">선택하지 않으면 하루 종일 사용할 수 있어요.</p>
    </fieldset>
    <div className="grid grid-cols-2 gap-2">
      <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">발행 수량 (장)<input type="number" inputMode="numeric" required min="1" max={Number.MAX_SAFE_INTEGER} step="1" className={INPUT} value={form.issueQty} onChange={(event) => set('issueQty', event.target.value)} /></label>
      <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">사용 한도 (선택)<input type="number" inputMode="numeric" min="1" max={Number.MAX_SAFE_INTEGER} step="1" className={INPUT} value={form.usageLimitQty} onChange={(event) => set('usageLimitQty', event.target.value)} /></label>
    </div>
    {error && <p role="alert" className="text-caption text-danger">{error}</p>}
    <Button type="submit" disabled={!ready}>입력 내용 미리보기</Button>
    {preview && ready && <Card tone="tint">
      <H2>쿠폰 미리보기</H2>
      <p className="break-words text-label font-bold text-ink">{form.name}</p>
      <P small>{selected.map((menu) => menu.name).join(' · ')}</P>
      <p className="text-h2 font-bold text-woori-deep">{form.discountType === 'RATE' ? `${form.discountValue}%` : `${won(Number(form.discountValue))}원`} 할인</p>
      <P small>{form.validFrom} ~ {form.validTo}</P>
      <P small>{form.daysOfWeek.length ? DAYS.filter((day) => form.daysOfWeek.includes(day.value)).map((day) => day.label).join('·') : '매일'} · {form.timeRanges.length ? form.timeRanges.map((range) => `${range.start}~${range.end}`).join(' · ') : '하루 종일'}</P>
      <P small>발행 {won(Number(form.issueQty))}장{form.usageLimitQty ? ` · 최대 ${won(Number(form.usageLimitQty))}회 사용` : ''}</P>
      <P tone="mute" small>미리보기예요. 쿠폰이 등록되거나 POS에 반영되지 않아요.</P>
    </Card>}
    <Button disabled>쿠폰 등록 준비 중</Button>
  </form>
}
