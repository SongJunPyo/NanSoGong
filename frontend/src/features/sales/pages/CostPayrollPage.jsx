import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { InlineError } from '@/components/ui/inline-error'
import { Modal } from '@/components/ui/modal'
import ExpenseScreen from '../components/ExpenseScreen'
import SalesDateRange from '../components/SalesDateRange'
import { ExpenseFacts, ReviewNotice, ReviewPageNav, reviewButton, reviewField } from '../components/ExpenseReviewParts'
import { useExpense, useExpenseBanks } from '../queries'
import useExpenseReviewAction from '../useExpenseReviewAction'
import { formatExpenseAmount } from '../expenseModel'
import { bankCategoryLabel, canSelectPayrollBank, canSplitPayroll, expenseMinorUnits, minorUnitsText, payrollReplacementRequest } from '../expenseReviewModel'
import { cashflowDefaultRange } from '@/utils/cashflow'

function PayrollContent({ id }) {
  const query = useExpense(id)
  return <>
    <Link to="/sales/costs/manage" className={reviewButton}>비용 목록으로</Link>
    {query.isError && <><InlineError>{query.error.message}</InlineError><button className={reviewButton} disabled={query.isFetching} onClick={() => query.refetch()}>급여 다시 조회</button></>}
    {!query.data && !query.isError && <p role="status">기존 급여를 불러오고 있어요…</p>}
    {query.data && <PayrollForm key={query.data.expenseId} expense={query.data} unavailable={query.isFetching || query.isError} />}
  </>
}

function PayrollForm({ expense, unavailable }) {
  const [params, setParams] = useState(() => ({ ...cashflowDefaultRange(new Date(`${expense.periodEnd}T12:00:00+09:00`)), page: 0 }))
  const [selection, setSelection] = useState([])
  const [confirm, setConfirm] = useState(false)
  const query = useExpenseBanks(params)
  const action = useExpenseReviewAction()
  // 현재 페이지에서 다시 받은 출금은 최신 연결·분류 상태로 검증한다. 다른 페이지는 서버가 저장 직전에 재검증한다.
  const parts = selection.map((part) => ({ ...part, ...query.data?.content.find((bank) => String(bank.bankTransactionId) === String(part.bankTransactionId)), memo: part.memo }))
  let validation = ''
  try { payrollReplacementRequest(expense, parts) } catch (err) { validation = err.message }
  const total = parts.reduce((sum, part) => sum + (expenseMinorUnits(part.amount) ?? 0n), 0n)
  const busy = action.isPending || query.isFetching || unavailable
  const toggle = (bank) => setSelection((rows) => rows.some((row) => row.bankTransactionId === bank.bankTransactionId)
    ? rows.filter((row) => row.bankTransactionId !== bank.bankTransactionId) : [...rows, { ...bank, memo: '' }])
  const replacePayroll = () => {
    try {
      const input = payrollReplacementRequest(expense, parts)
      action.run({ type: 'payroll', id: expense.expenseId, parts: input }, '급여를 개별 비용으로 나눴어요. 원래 합계는 제외해 한 번만 계산해요.')
    } catch (err) { action.showError(err.message) }
  }
  return <>
    <ExpenseFacts expense={expense} />
    <ReviewNotice action={action} />
    {!canSplitPayroll(expense) ? <p className="rounded-input bg-woori-tint p-4 text-label">현재 나눌 수 있는 급여 합계가 아니에요. 이미 나눈 급여는 원본이 제외되고 개별 비용이 목록에 남아요.</p> : <>
      <p className="text-label text-ink-sub">직접 입력한 급여 합계를 직원별 출금으로 바꿔요. 기존 합계는 제외하고, 같은 적용 기간·반영 방식의 개별 급여를 만들어요. 총 비용은 늘어나지 않아요.</p>
      <p className="text-caption text-ink-sub">비용에 연결되지 않은 인건비 출금을 2~100개 선택해 주세요. 분류가 다르면 거래 분류 화면에서 먼저 확인해 주세요.</p>
      <Link className={reviewButton} to="/sales/costs/classify">출금 분류 확인하기</Link>
      <SalesDateRange range={params} onChange={(range) => setParams({ ...range, page: 0 })} usageNote="개별 급여가 출금된 날짜로 찾아요. 다른 페이지·기간에서 고른 거래도 선택 목록에 남아요." />
      <div className="flex flex-wrap items-center justify-between gap-2"><h3 className="text-body font-bold">급여 출금 선택</h3><button className={reviewButton} disabled={busy} onClick={() => { action.clearFeedback(); query.refetch() }}>{query.isFetching ? '조회 중…' : '출금 새로고침'}</button></div>
      {query.isError ? <InlineError>{query.error.message}</InlineError> : !query.data ? <p role="status">출금을 불러오고 있어요…</p> : <>
        {query.data.content.length === 0 && <p className="text-label text-ink-sub">이 기간에 받은 출금이 없어요. 날짜와 금융 연동 상태를 확인해 주세요.</p>}
        {query.data.content.map((bank) => {
          const checked = selection.some((part) => part.bankTransactionId === bank.bankTransactionId)
          return <label key={bank.bankTransactionId} className="flex min-w-0 items-start gap-3 rounded-input border border-line p-3 text-label">
            <input type="checkbox" className="mt-1" checked={checked} disabled={busy || (!checked && (!canSelectPayrollBank(bank) || selection.length >= 100))} onChange={() => toggle(bank)} />
            <span className="min-w-0 break-words">{bank.date} · #{bank.bankTransactionId} · {bank.description || '내용 없는 출금'}<br /><strong>{formatExpenseAmount(bank.amount)}</strong> · {bankCategoryLabel(bank.category)}{bank.linkedExpenseId != null ? ' · 이미 비용 연결됨' : ''}</span>
          </label>
        })}
        <ReviewPageNav query={query} page={params.page} onPage={(page) => setParams({ ...params, page })} label="급여 출금" />
      </>}
      <section aria-label="선택한 급여 출금" className="flex min-w-0 flex-col gap-3 rounded-input bg-woori-tint p-4">
        <h3 className="text-body font-bold">선택 {parts.length}건 · 합계 {formatExpenseAmount(minorUnitsText(total))}</h3>
        <p className="text-caption text-ink-sub">기존 급여: {formatExpenseAmount(expense.amount)} · 선택 합계가 같아야 해요. 저장할 때 각 출금의 최신 상태를 서버가 다시 확인해요.</p>
        {parts.map((part) => <div key={part.bankTransactionId} className="flex min-w-0 flex-col gap-2 border-t border-line pt-3">
          <p className="text-label">#{part.bankTransactionId} · {part.date} · {formatExpenseAmount(part.amount)}</p>
          <label className="flex flex-col gap-2 text-caption font-bold">개별 급여 메모 (선택)<input className={reviewField} value={part.memo} maxLength={255} disabled={busy} onChange={(e) => setSelection((rows) => rows.map((row) => row.bankTransactionId === part.bankTransactionId ? { ...row, memo: e.target.value } : row))} /></label>
          <button className={reviewButton} disabled={busy} onClick={() => toggle(part)}>선택 해제 #{part.bankTransactionId}</button>
        </div>)}
      </section>
      {validation && <p className="text-caption text-warning">{validation}</p>}
      <button className={`${reviewButton} bg-woori-deep text-white`} disabled={busy || query.isError || Boolean(validation)} onClick={() => setConfirm(true)}>급여 합계 나누기</button>
    </>}
    <Modal open={confirm && canSplitPayroll(expense)} onOpenChange={setConfirm} title="급여 합계를 개별 비용으로 바꿀까요?" description={`기존 비용 #${expense.expenseId}는 제외하고 선택한 ${parts.length}건으로 바꿔요. 기존 적용 기간과 반영 방식은 유지돼요.`}
      confirmLoading={action.isPending} confirmDisabled={busy || query.isError || Boolean(validation)} confirmLabel="확인하고 나누기"
      onConfirm={replacePayroll}>
      <p className="text-label">선택 합계: {formatExpenseAmount(minorUnitsText(total))}</p>
      <InlineError>{action.error}</InlineError>
    </Modal>
  </>
}

export default function CostPayrollPage() {
  const { expenseId } = useParams()
  return <ExpenseScreen title="급여 합계 나누기"><PayrollContent key={expenseId} id={expenseId} /></ExpenseScreen>
}
