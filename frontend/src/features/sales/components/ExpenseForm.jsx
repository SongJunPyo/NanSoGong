import { useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { InlineError } from '@/components/ui/inline-error'
import { useExpenseActions } from '@/features/sales/queries'
import { EXPENSE_ALLOCATIONS, EXPENSE_CATEGORIES, EXPENSE_STATUSES, expenseAmountNeedsReview, expenseDraft, expenseDraftError, expenseManageUrl, expenseSaveMessage, toExpenseRequest } from '@/features/sales/expenseModel'
import { newId } from '@/utils/id'

const field = 'h-12 w-full min-w-0 rounded-input border border-line bg-surface-muted px-3 text-label outline-none focus:ring-2 focus:ring-woori-blue disabled:opacity-60'

export default function ExpenseForm({ expense, category }) {
  const [draft, setDraft] = useState(() => expenseDraft(expense, category))
  const [error, setError] = useState('')
  const action = useExpenseActions()
  const navigate = useNavigate()
  const lock = useRef(false)
  const attempt = useRef(null)
  const linked = expense?.bankTransactionId != null
  const set = (key, value) => setDraft((current) => {
    const next = { ...current, [key]: value }
    if (next.allocation === 'ON_DATE') next.periodEnd = next.periodStart
    return next
  })
  const save = async (event) => {
    event.preventDefault()
    if (lock.current) return
    const invalid = expenseDraftError(draft)
    if (invalid) { setError(invalid); return }
    const input = toExpenseRequest(draft)
    const fingerprint = JSON.stringify(input)
    if (attempt.current?.fingerprint !== fingerprint) attempt.current = { fingerprint, key: newId() }
    lock.current = true; setError('')
    try {
      await action.mutateAsync(expense
        ? { type: 'update', id: expense.expenseId, input }
        : { type: 'create', input, key: attempt.current.key }, {
        onSuccess: (result) => { if (action.isCurrent()) navigate(expenseManageUrl(result), { state: { expenseNotice: expenseSaveMessage(result) } }) },
        onError: (err) => { if (action.isCurrent()) setError(err.message) },
      })
    } catch { /* 화면을 떠나면 per-call 콜백이 실행되지 않는다. 오류 표시는 위 콜백에서 한다. */ }
    finally { lock.current = false }
  }
  return <form onSubmit={save} noValidate className="flex min-w-0 flex-col gap-4">
    <p className="text-caption text-ink-sub">임대료 · 인건비 등 운영 비용을 기록해요. 우유 · 원두 등 재료 구매 대금은 입출금으로 관리하고, 판매분 재료 · 포장재 원가에 다시 더하지 않아요.</p>
    {expense && <p className="rounded-input bg-woori-tint p-3 text-caption text-woori-deep">현재 상태: {EXPENSE_STATUSES[expense.status] ?? expense.status} · {expense.source === 'BANK' ? '금융 거래에서 등록' : '직접 등록'}{expense.bankDate ? ` · 출금일 ${expense.bankDate}` : ''}</p>}
    {expenseAmountNeedsReview(expense?.amount) && <p className="text-caption text-danger">큰 금액의 원본 소수를 정확히 읽지 못했어요. 원본 금액을 확인하고 다시 입력해 주세요.{linked ? ' 출금 연결 비용은 금액이 읽기 전용이라 원본 확인 전 수정할 수 없어요.' : ''}</p>}
    <fieldset disabled={action.isPending} className="flex min-w-0 flex-col gap-4">
      <label className="flex flex-col gap-2 text-label font-bold">비용 항목
        <select className={field} value={draft.category} onChange={(e) => set('category', e.target.value)}>{Object.entries(EXPENSE_CATEGORIES).map(([code, name]) => <option key={code} value={code}>{name}</option>)}</select>
      </label>
      <label className="flex flex-col gap-2 text-label font-bold">금액 (원)
        <input className={field} inputMode="decimal" value={draft.amount} readOnly={linked} maxLength={24} placeholder="예: 1500000" onChange={(e) => set('amount', e.target.value)} />
      </label>
      {linked && <p className="text-caption text-ink-sub">출금에 연결된 비용의 금액은 바꿀 수 없어요. 출금일과 비용 적용 기간은 별개예요.</p>}
      <label className="flex flex-col gap-2 text-label font-bold">반영 방식
        <select className={field} value={draft.allocation} onChange={(e) => set('allocation', e.target.value)}>{Object.entries(EXPENSE_ALLOCATIONS).map(([code, text]) => <option key={code} value={code}>{text}</option>)}</select>
      </label>
      <div className="grid min-w-0 gap-3 sm:grid-cols-2">
        {[['periodStart', '적용 시작일'], ['periodEnd', '적용 종료일']].map(([key, label]) => <label key={key} className="flex min-w-0 flex-col gap-2 text-label font-bold">{label}
          <input type="date" className={field} min="0001-01-01" max="9999-12-31" value={draft[key]} disabled={key === 'periodEnd' && draft.allocation === 'ON_DATE'} onChange={(e) => set(key, e.target.value)} />
        </label>)}
      </div>
      <p className="text-caption text-ink-sub">{draft.allocation === 'EVEN' ? '시작일과 종료일을 포함한 모든 날짜에 나누어 계산해요. 매달 자동으로 등록되지는 않아요.' : '발생일 하루에 금액 전부를 반영해요.'}</p>
      <label className="flex flex-col gap-2 text-label font-bold">메모 (선택)
        <textarea className={`${field} min-h-24 py-3`} maxLength={255} value={draft.memo} placeholder="비용을 구분할 메모를 적어 주세요." onChange={(e) => set('memo', e.target.value)} />
      </label>
    </fieldset>
    <InlineError>{error}</InlineError>
    <button type="submit" disabled={action.isPending} className="min-h-12 rounded-input bg-woori-deep px-4 text-label font-bold text-white disabled:opacity-60">{action.isPending ? '저장하는 중…' : expense ? '수정 저장' : '비용 저장'}</button>
    <Link to="/sales/costs/manage" className="min-h-11 content-center text-center text-label font-bold text-woori-deep">비용 목록으로</Link>
  </form>
}
