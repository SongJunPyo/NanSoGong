import { useRef, useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router-dom'
import { InlineError } from '@/components/ui/inline-error'
import ExpenseScreen from '@/features/sales/components/ExpenseScreen'
import ExpenseConfirmations from '@/features/sales/components/ExpenseConfirmations'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import { useExpenseActions, useExpenses } from '@/features/sales/queries'
import { EXPENSE_ALLOCATIONS, EXPENSE_CATEGORIES, EXPENSE_STATUSES, expenseSaveMessage, formatExpenseAmount } from '@/features/sales/expenseModel'
import { cashflowDefaultRange, cashflowRangeError } from '@/utils/cashflow'
import { canSplitPayroll } from '@/features/sales/expenseReviewModel'

function ExpenseRow({ expense, disabled, onStatus }) {
  const candidate = expense.status === 'DUPLICATE_CANDIDATE'
  return <article className="flex min-w-0 flex-col gap-2 rounded-input border border-line p-4">
    <div className="flex flex-wrap items-center justify-between gap-2"><h4 className="text-label font-bold">{EXPENSE_CATEGORIES[expense.category] ?? expense.category}</h4><p className="num text-body font-bold">{formatExpenseAmount(expense.amount)}</p></div>
    <p className={`text-caption font-bold ${candidate ? 'text-warning' : 'text-ink-sub'}`}>{EXPENSE_STATUSES[expense.status] ?? expense.status} · {expense.source === 'BANK' ? '금융 거래에서 등록' : '직접 등록'}</p>
    <p className="text-caption text-ink-sub">{expense.periodStart} ~ {expense.periodEnd} · {EXPENSE_ALLOCATIONS[expense.allocation]}</p>
    {expense.bankDate && <p className="text-caption text-ink-sub">연결된 출금일: {expense.bankDate}</p>}
    {expense.memo && <p className="break-words text-label">{expense.memo}</p>}
    {candidate && <div className="rounded-input bg-warning-bg p-3 text-caption text-warning"><p>중복 후보는 예상 이익 계산에 반영하지 않아요.</p><Link to={`/sales/costs/classify?expenseId=${expense.expenseId}`} className="mt-1 inline-flex min-h-11 items-center font-bold underline">중복 비용 확인하기</Link></div>}
    {expense.duplicateOfExpenseId && <p className="text-caption text-ink-sub">기존 비용 #{expense.duplicateOfExpenseId}에 연결해 제외된 기록이에요.</p>}
    <div className="flex flex-wrap gap-2">
      {canSplitPayroll(expense) && <Link to={`/sales/costs/${expense.expenseId}/payroll`} className="inline-flex min-h-11 items-center rounded-input border border-line px-3 text-label font-bold text-woori-deep">급여 합계 나누기</Link>}
      {!expense.duplicateOfExpenseId && <>
        <Link to={`/sales/costs/${expense.expenseId}/edit`} className="inline-flex min-h-11 items-center rounded-input border border-line px-3 text-label font-bold text-woori-deep">수정</Link>
        <button disabled={disabled} onClick={() => onStatus(expense.expenseId, expense.status === 'EXCLUDED' ? 'APPLIED' : 'EXCLUDED')} className="min-h-11 rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-40">{expense.status === 'EXCLUDED' ? '다시 반영 요청' : '계산에서 제외'}</button>
      </>}
    </div>
  </article>
}

function ManageContent() {
  const [search] = useSearchParams()
  const location = useLocation()
  const [params, setParams] = useState(() => {
    const range = { from: search.get('from'), to: search.get('to') }
    return { ...(cashflowRangeError(range) ? cashflowDefaultRange() : range), category: '', status: '', page: 0 }
  })
  const [notice, setNotice] = useState(location.state?.expenseNotice ?? '')
  const [error, setError] = useState('')
  const query = useExpenses(params)
  const action = useExpenseActions()
  const lock = useRef(false)
  const change = (next) => { setParams((current) => ({ ...current, ...next, page: 0 })); setNotice(''); setError('') }
  const run = async (command, confirmation) => {
    if (lock.current) return
    lock.current = true; setError(''); setNotice('')
    try {
      await action.mutateAsync(command, {
        onSuccess: (result) => { if (action.isCurrent()) setNotice(confirmation ?? expenseSaveMessage(result)) },
        onError: (err) => { if (action.isCurrent()) setError(err.message) },
      })
    } catch { /* 이동한 화면에 늦은 오류·성공 안내를 표시하지 않는다. */ }
    finally { lock.current = false }
  }
  return <>
    <div className="flex flex-wrap gap-2"><Link to="/sales/costs/new" className="inline-flex min-h-11 items-center rounded-input bg-woori-deep px-4 text-label font-bold text-white">비용 추가</Link><Link to="/sales/costs/classify" className="inline-flex min-h-11 items-center rounded-input border border-line px-4 text-label font-bold text-woori-deep">거래 분류 · 중복 확인</Link><Link to="/sales/costs" className="inline-flex min-h-11 items-center rounded-input border border-line px-4 text-label font-bold text-woori-deep">예상 이익 확인</Link></div>
    <p className="text-caption text-ink-sub">금액은 배분 전 비용 원본이에요. 적용 기간이 조회 기간과 겹치는 비용을 보여 줘요. 재료 구매 대금은 운영 비용에 다시 넣지 않아요.</p>
    {notice && <p role="status" className="rounded-input bg-woori-tint p-3 text-label text-woori-deep">{notice}</p>}
    <InlineError>{error}</InlineError>
    <SalesDateRange range={{ from: params.from, to: params.to }} onChange={change} usageNote="선택한 적용 기간과 겹치는 비용 목록을 조회해요. 원본 금액과 이 기간 반영액은 다를 수 있어요." />
    <div className="grid grid-cols-2 gap-3">
      {[['category', '비용 분류', EXPENSE_CATEGORIES], ['status', '반영 상태', EXPENSE_STATUSES]].map(([key, label, options]) => <label key={key} className="flex min-w-0 flex-col gap-2 text-label font-bold">{label}
        <select className="h-11 min-w-0 rounded-input border border-line bg-surface-muted px-2" value={params[key]} onChange={(e) => change({ [key]: e.target.value })}><option value="">전체</option>{Object.entries(options).map(([code, text]) => <option key={code} value={code}>{text}</option>)}</select>
      </label>)}
    </div>
    <section aria-label="비용 목록" aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-3">
      <div className="flex items-center justify-between gap-2"><h3 className="text-body font-bold">비용 목록{query.data ? ` · ${query.data.totalElements}건` : ''}</h3><button disabled={query.isFetching} onClick={() => query.refetch()} className="min-h-11 px-2 text-label font-bold text-woori-deep">{query.isFetching ? '조회 중…' : '새로고침'}</button></div>
      {query.isError ? <InlineError>{query.error.message}</InlineError> : !query.data ? <p role="status">비용을 불러오고 있어요…</p>
        : <>
          {query.data.content.length === 0 && <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">이 조건에 맞는 비용 기록이 없어요. 실제 비용이 0원이라는 뜻은 아니에요.</p>}
          {query.data.content.map((expense) => <ExpenseRow key={expense.expenseId} expense={expense} disabled={action.isPending} onStatus={(id, status) => run({ type: 'status', id, status })} />)}
          <nav aria-label="비용 목록 페이지" className="flex items-center justify-between gap-2 text-label">
            <button className="min-h-11 px-3 font-bold text-woori-deep disabled:opacity-40" disabled={params.page === 0 || query.isFetching} onClick={() => setParams({ ...params, page: params.page - 1 })}>이전</button>
            <span>{query.data.totalPages ? `${params.page + 1} / ${query.data.totalPages}` : '0 / 0'}</span>
            <button className="min-h-11 px-3 font-bold text-woori-deep disabled:opacity-40" disabled={query.data.last || query.isFetching} onClick={() => setParams({ ...params, page: params.page + 1 })}>다음</button>
          </nav>
        </>}
    </section>
    <ExpenseConfirmations initialMonth={params.to.slice(0, 7)} action={action} run={run} />
  </>
}

export default function CostManagePage() {
  return <ExpenseScreen title="비용 관리"><ManageContent /></ExpenseScreen>
}
