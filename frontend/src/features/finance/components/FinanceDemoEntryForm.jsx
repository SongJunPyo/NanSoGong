import { useState } from 'react'
import { InlineError } from '@/components/ui/inline-error'
import { FINANCE_ACTION, FINANCE_INPUT, FINANCE_PRIMARY } from '../fundsPlanModel'
import { FINANCE_PLAN_DAYS, financeDemoAddDays, financeDemoSaveEntry } from '../financeDemo'

export default function FinanceDemoEntryForm({ entry, today, defaultDate, accounts, onSave, onRemove, onCancel }) {
  const [input, setInput] = useState(() => entry ?? { name: '', date: defaultDate < today ? today : defaultDate, amount: '', direction: 'OUT', accountId: accounts[0]?.id ?? '' })
  const [error, setError] = useState(null)
  const change = (key, value) => setInput((current) => ({ ...current, [key]: value }))
  const submit = (event) => {
    event.preventDefault()
    try { onSave(financeDemoSaveEntry({ ...input, date: new FormData(event.currentTarget).get('date') }, today, entry?.id)) }
    catch (cause) { setError(cause.message) }
  }
  return <form onSubmit={submit} className="flex flex-col gap-3 pb-4">
    <label className="flex flex-col gap-1 text-caption text-ink-sub">일정 이름<input required maxLength={40} className={FINANCE_INPUT} value={input.name} onChange={(event) => change('name', event.target.value)} placeholder="예: 추가 원두 대금" /></label>
    <div className="grid grid-cols-2 gap-3">
      <label className="flex min-w-0 flex-col gap-1 text-caption text-ink-sub">예정일<input required name="date" type="date" min={today} max={financeDemoAddDays(today, FINANCE_PLAN_DAYS - 1)} className={`${FINANCE_INPUT} px-2`} defaultValue={input.date} /></label>
      <label className="flex min-w-0 flex-col gap-1 text-caption text-ink-sub">금액 (원)<input required inputMode="numeric" className={FINANCE_INPUT} value={input.amount} onChange={(event) => change('amount', event.target.value)} placeholder="예: 150000" /></label>
    </div>
    <div className="grid grid-cols-2 gap-3">
      <label className="flex min-w-0 flex-col gap-1 text-caption text-ink-sub">종류<select className={`${FINANCE_INPUT} px-2`} value={input.direction} onChange={(event) => change('direction', event.target.value)}><option value="OUT">출금 예정</option><option value="IN">입금 예정</option></select></label>
      <label className="flex min-w-0 flex-col gap-1 text-caption text-ink-sub">계좌<select className={`${FINANCE_INPUT} px-2`} value={input.accountId} onChange={(event) => change('accountId', event.target.value)}>{accounts.map((account) => <option key={account.id} value={account.id}>{account.name}</option>)}</select></label>
    </div>
    {error && <InlineError>{error}</InlineError>}
    <div className="mt-1 flex gap-2"><button type="button" className={`${FINANCE_ACTION} flex-1 bg-surface-muted`} onClick={onCancel}>취소</button><button type="submit" className={`${FINANCE_PRIMARY} flex-1`}>{entry ? '수정하기' : '추가하기'}</button></div>
    {onRemove && <button type="button" className={`${FINANCE_ACTION} self-center text-danger`} onClick={onRemove}>{entry.id.startsWith('manual-') ? '일정 삭제' : '수정 전 예시로 되돌리기'}</button>}
  </form>
}
