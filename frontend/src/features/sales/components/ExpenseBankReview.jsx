import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { InlineError } from '@/components/ui/inline-error'
import { useExpenses } from '../queries'
import { EXPENSE_ALLOCATIONS, EXPENSE_CATEGORIES, formatExpenseAmount } from '../expenseModel'
import { BANK_COST_CATEGORIES, bankCategoryLabel, bankCostDraft, bankCostRequest, bankDraftError, canLinkExpense } from '../expenseReviewModel'
import { ExpenseFacts, ReviewNotice, ReviewPageNav, reviewButton, reviewField } from './ExpenseReviewParts'
import SalesDateRange from './SalesDateRange'
import { cashflowDefaultRange } from '@/utils/cashflow'
import { newId } from '@/utils/id'

function ExistingExpensePicker({ bank, action }) {
  const [params, setParams] = useState(() => ({ ...cashflowDefaultRange(new Date(`${bank.date}T12:00:00+09:00`)), category: bank.category, status: 'APPLIED', page: 0 }))
  const [selected, setSelected] = useState(null)
  const query = useExpenses(params)
  const target = query.data?.content.find((expense) => String(expense.expenseId) === selected)
  return <div className="flex min-w-0 flex-col gap-3 border-t border-line pt-3">
    <p className="text-label font-bold">직접 입력한 기존 비용에 연결</p>
    <p className="text-caption text-ink-sub">같은 금액·분류의 반영 중 비용을 선택해요. 비용은 새로 추가하지 않아요. 출금 여러 건을 비용 한 건에 연결할 수는 없어요.</p>
    <SalesDateRange range={params} onChange={(range) => { setParams({ ...params, ...range, page: 0 }); setSelected(null) }} usageNote="기존 비용의 적용 기간으로 찾아요. 출금일과 비용 적용 기간은 달라도 돼요." />
    {query.isError && <InlineError>{query.error.message}</InlineError>}
    {query.isFetching && <p role="status" className="text-caption">기존 비용 조회 중…</p>}
    <label className="flex min-w-0 flex-col gap-2 text-label font-bold">연결할 기존 비용
      <select className={reviewField} value={selected ?? ''} disabled={query.isFetching || query.isError || action.isPending} onChange={(e) => setSelected(e.target.value || null)}>
        <option value="">비용을 선택해 주세요</option>
        {query.data?.content.map((expense) => <option key={expense.expenseId} value={expense.expenseId} disabled={!canLinkExpense(bank, expense)}>#{expense.expenseId} · {formatExpenseAmount(expense.amount)} · {expense.periodStart} ~ {expense.periodEnd} · {expense.memo || '메모 없음'}{!canLinkExpense(bank, expense) ? ' (연결 불가)' : ''}</option>)}
      </select>
    </label>
    {query.data?.content.length === 0 && <p className="text-caption text-ink-sub">이 페이지에는 연결할 기존 비용이 없어요. 기간을 바꾸거나 새 비용으로 등록해 주세요.</p>}
    {target && <ExpenseFacts expense={target} />}
    <ReviewPageNav query={query} page={params.page} onPage={(page) => { setParams({ ...params, page }); setSelected(null) }} label="연결할 비용" disabled={action.isPending} />
    <button className={reviewButton} disabled={!target || !canLinkExpense(bank, target) || query.isFetching || query.isError || action.isPending} onClick={() => action.run({ type: 'bankLink', id: target.expenseId, bankId: bank.bankTransactionId }, '기존 비용에 출금 근거를 연결했어요. 같은 비용을 다시 추가하지 않았어요.')}>선택한 기존 비용에 연결</button>
  </div>
}

function BankCostForm({ bank, action }) {
  const [mode, setMode] = useState('create')
  const [draft, setDraft] = useState(() => bankCostDraft(bank))
  const [error, setError] = useState('')
  const attempt = useRef(null)
  const set = (key, value) => setDraft((current) => {
    const next = { ...current, [key]: value }
    if (next.allocation === 'ON_DATE') next.periodEnd = next.periodStart
    return next
  })
  const save = (event) => {
    event.preventDefault()
    const invalid = bankDraftError(bank, draft)
    if (invalid) { setError(invalid); return }
    try {
      const input = bankCostRequest(bank, draft)
      const fingerprint = JSON.stringify(input)
      if (attempt.current?.fingerprint !== fingerprint) attempt.current = { fingerprint, key: newId() }
      setError('')
      action.run({ type: 'bankCreate', bankId: bank.bankTransactionId, input, key: attempt.current.key })
    } catch (err) { setError(err.message) }
  }
  return <>
    <div className="flex flex-wrap gap-2" aria-label="비용 처리 선택">{[['create', '새 비용으로 등록'], ['link', '기존 비용에 연결']].map(([value, label]) => <button key={value} className={reviewButton} aria-pressed={mode === value} disabled={action.isPending} onClick={() => setMode(value)}>{label}</button>)}</div>
    {mode === 'link' ? <ExistingExpensePicker bank={bank} action={action} /> : <form noValidate onSubmit={save} className="flex min-w-0 flex-col gap-3 border-t border-line pt-3">
      <p className="text-caption text-ink-sub">금액은 출금 원본 {formatExpenseAmount(bank.amount)}이에요. 기본은 출금일 하루 반영이며, 월세 등은 적용 기간을 바꿀 수 있어요. 이미 입력한 비용이면 기존 비용에 연결해 주세요.</p>
      <fieldset disabled={action.isPending} className="flex min-w-0 flex-col gap-3">
        <label className="flex flex-col gap-2 text-label font-bold">반영 방식<select className={reviewField} value={draft.allocation} onChange={(e) => set('allocation', e.target.value)}>{Object.entries(EXPENSE_ALLOCATIONS).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>
        <div className="grid min-w-0 gap-3 sm:grid-cols-2">{[['periodStart', '적용 시작일'], ['periodEnd', '적용 종료일']].map(([key, label]) => <label key={key} className="flex min-w-0 flex-col gap-2 text-label font-bold">{label}<input type="date" min="0001-01-01" max="9999-12-31" className={reviewField} value={draft[key]} disabled={key === 'periodEnd' && draft.allocation === 'ON_DATE'} onChange={(e) => set(key, e.target.value)} /></label>)}</div>
        <label className="flex flex-col gap-2 text-label font-bold">비용 메모 (선택)<input className={reviewField} value={draft.memo} maxLength={255} onChange={(e) => set('memo', e.target.value)} /></label>
      </fieldset>
      <InlineError>{error}</InlineError>
      <button className={reviewButton} type="submit" disabled={action.isPending}>출금을 새 비용으로 저장</button>
    </form>}
  </>
}

export default function ExpenseBankReview({ bank, action }) {
  const [open, setOpen] = useState(false)
  const [category, setCategory] = useState(BANK_COST_CATEGORIES[bank.category] ? bank.category : '')
  return <article className="flex min-w-0 flex-col gap-3 rounded-input border border-line bg-white p-4">
    <div className="flex flex-wrap items-center justify-between gap-2"><h4 className="break-words text-label font-bold">{bank.description || '내용 없는 출금'}</h4><p className="num font-bold">{formatExpenseAmount(bank.amount)}</p></div>
    <p className="text-caption text-ink-sub">{bank.date} 출금 · #{bank.bankTransactionId} · {bankCategoryLabel(bank.category)} · {bank.categorySource === 'OWNER' ? '사장님 확인' : '자동 분류 · 확인 가능'}</p>
    <p className="text-caption text-ink-sub">{bank.linkedExpenseId != null ? `비용 #${bank.linkedExpenseId}에 연결됨 · 반영 여부는 비용 상세에서 확인해 주세요.` : '비용 미연결 · 분류만으로 예상 이익에 반영되지는 않아요.'}</p>
    <button className={reviewButton} aria-expanded={open} disabled={action.isPending} onClick={() => setOpen(!open)}>{open ? '거래 확인 닫기' : '거래 확인하기'}</button>
    {open && <>
      <label className="flex min-w-0 flex-col gap-2 text-label font-bold">출금 분류<select className={reviewField} value={category} disabled={action.isPending} onChange={(e) => setCategory(e.target.value)}><option value="">분류를 선택해 주세요</option>{Object.entries(BANK_COST_CATEGORIES).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>
      <p className="text-caption text-ink-sub">{bank.linkedExpenseId != null ? '분류를 바꾸면 연결된 비용도 바뀌어요. 재료 구매 대금으로 바꾸면 그 비용은 계산에서 제외돼요.' : bank.categorySource === 'OWNER' ? '분류를 확인했어요. 새 비용 등록 또는 기존 비용 연결을 선택해 주세요.' : '자동 분류를 확인하고 분류를 저장한 뒤 등록·연결해 주세요.'}</p>
      <button className={reviewButton} disabled={!category || action.isPending} onClick={() => action.run({ type: 'classifyBank', bankId: bank.bankTransactionId, category }, bank.linkedExpenseId != null ? '분류와 연결된 비용 상태를 갱신했어요. 비용 목록에서 반영 여부를 확인해 주세요.' : '출금 분류를 저장했어요. 비용 계산에 반영하려면 등록 또는 연결을 진행해 주세요.')}>분류 저장</button>
      {bank.category === 'SUPPLIER_PAYMENT' && <p className="rounded-input bg-warning-bg p-3 text-caption text-warning">재료 구매 대금은 입출금에 남기고 운영 비용에서 다시 빼지 않아요. 판매분 재료 · 포장재 원가로 따로 반영해요.</p>}
      {category !== bank.category && <p className="text-caption text-warning">선택한 분류를 먼저 저장한 뒤 비용 등록·연결을 진행해 주세요.</p>}
      {bank.linkedExpenseId != null ? <Link className={reviewButton} to={`/sales/costs/${bank.linkedExpenseId}/edit`}>연결된 비용 확인</Link>
        : bank.categorySource === 'OWNER' && category === bank.category && EXPENSE_CATEGORIES[bank.category] && <BankCostForm key={bank.category} bank={bank} action={action} />}
    </>}
    <ReviewNotice action={action} target={`bank:${bank.bankTransactionId}`} />
  </article>
}
