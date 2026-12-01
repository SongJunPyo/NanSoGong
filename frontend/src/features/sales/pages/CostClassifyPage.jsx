import { useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { InlineError } from '@/components/ui/inline-error'
import ExpenseScreen from '../components/ExpenseScreen'
import ExpenseBankReview from '../components/ExpenseBankReview'
import ExpenseDuplicateReview from '../components/ExpenseDuplicateReview'
import { ReviewPageNav, reviewButton } from '../components/ExpenseReviewParts'
import SalesDateRange from '../components/SalesDateRange'
import { useExpenseBanks, useExpenses } from '../queries'
import useExpenseReviewAction from '../useExpenseReviewAction'
import { formatExpenseAmount, EXPENSE_CATEGORIES } from '../expenseModel'
import { cashflowDefaultRange, cashflowRangeError } from '@/utils/cashflow'

function ReviewContent() {
  const [search, setSearch] = useSearchParams()
  const [range, setRange] = useState(() => {
    const value = { from: search.get('from'), to: search.get('to') }
    return cashflowRangeError(value) ? cashflowDefaultRange() : value
  })
  const [bankPage, setBankPage] = useState(0)
  const [duplicatePage, setDuplicatePage] = useState(0)
  const banks = useExpenseBanks({ ...range, page: bankPage })
  const duplicates = useExpenses({ ...range, status: 'DUPLICATE_CANDIDATE', page: duplicatePage })
  const action = useExpenseReviewAction()
  const id = search.get('expenseId')
  return <>
    <div className="flex flex-wrap gap-2"><Link className={reviewButton} to="/sales/costs/manage">비용 목록으로</Link><Link className={reviewButton} to="/sales/costs">예상 이익 확인</Link></div>
    <p className="text-label text-ink-sub">받아 둔 출금을 분류하고 비용에 등록·연결해요. 실제 금융 거래 수집이나 출금 실행 기능은 아니에요.</p>
    {id && <ExpenseDuplicateReview key={id} id={id} action={action} onClose={() => {
      const next = new URLSearchParams(search); next.delete('expenseId'); setSearch(next)
    }} />}
    <SalesDateRange range={range} onChange={(next) => { setRange(next); setBankPage(0); setDuplicatePage(0) }} usageNote="출금은 출금일로, 중복 비용은 적용 기간이 겹치는 기록으로 조회해요. 기록이 없다고 지출이 0원인 것은 아니에요." />
    <section aria-label="받은 출금 거래" aria-busy={banks.isFetching} className="flex min-w-0 flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2"><h3 className="text-body font-bold">받은 출금 거래{banks.data ? ` · ${banks.data.totalElements}건` : ''}</h3><button className={reviewButton} disabled={banks.isFetching || action.isPending} onClick={() => { action.clearFeedback(); banks.refetch() }}>{banks.isFetching ? '조회 중…' : '출금 새로고침'}</button></div>
      {banks.isError && <InlineError>{banks.error.message}{banks.data ? ' 이전에 받은 거래를 표시하고 있어요. 최신 상태는 새로고침으로 확인해 주세요.' : ''}</InlineError>}
      {!banks.data ? !banks.isError && <p role="status">출금을 불러오고 있어요…</p> : <>
        {banks.data.content.length === 0 && <p className="rounded-input bg-surface-muted p-4 text-label">이 기간에 받은 출금 기록이 없어요. 입출금 화면에서 금융 연동 상태와 수신 기간도 확인해 주세요.</p>}
        {banks.data.content.map((bank) => <ExpenseBankReview key={bank.bankTransactionId} bank={bank} action={action} />)}
        <ReviewPageNav query={banks} page={bankPage} onPage={setBankPage} label="받은 출금" disabled={action.isPending} />
      </>}
      <Link to="/sales/cashflow" className="min-h-11 content-center text-label font-bold text-woori-deep">입출금 확인하기</Link>
    </section>
    <section aria-label="중복 확인 대기 목록" aria-busy={duplicates.isFetching} className="flex min-w-0 flex-col gap-3 border-t border-line pt-4">
      <div className="flex flex-wrap items-center justify-between gap-2"><h3 className="text-body font-bold">중복 확인 대기{duplicates.data ? ` · ${duplicates.data.totalElements}건` : ''}</h3><button className={reviewButton} disabled={duplicates.isFetching} onClick={() => duplicates.refetch()}>중복 목록 새로고침</button></div>
      {duplicates.isError ? <InlineError>{duplicates.error.message}</InlineError> : !duplicates.data ? <p role="status">중복 비용을 불러오고 있어요…</p> : <>
        {duplicates.data.content.length === 0 && <p className="text-label text-ink-sub">이 기간에 중복 확인을 기다리는 비용은 없어요.</p>}
        {duplicates.data.content.map((expense) => <button key={expense.expenseId} disabled={action.isPending} className={`${reviewButton} text-left`} onClick={() => setSearch({ ...Object.fromEntries(search), expenseId: expense.expenseId })}>#{expense.expenseId} · {EXPENSE_CATEGORIES[expense.category]} · {formatExpenseAmount(expense.amount)} · 중복 확인하기</button>)}
        <ReviewPageNav query={duplicates} page={duplicatePage} onPage={setDuplicatePage} label="중복 비용" disabled={action.isPending} />
      </>}
    </section>
  </>
}

export default function CostClassifyPage() {
  return <ExpenseScreen title="거래 분류 · 중복 확인"><ReviewContent /></ExpenseScreen>
}
