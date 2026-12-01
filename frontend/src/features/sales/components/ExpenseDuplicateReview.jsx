import { useEffect, useRef, useState } from 'react'
import { InlineError } from '@/components/ui/inline-error'
import { Modal } from '@/components/ui/modal'
import { useExpense, useExpenseDuplicates } from '../queries'
import { canMergeExpenses } from '../expenseReviewModel'
import { ExpenseFacts, ReviewNotice, ReviewPageNav, reviewButton } from './ExpenseReviewParts'

export default function ExpenseDuplicateReview({ id, action, onClose }) {
  const ref = useRef(null)
  useEffect(() => { ref.current?.scrollIntoView({ block: 'start', behavior: 'auto' }) }, [])
  const [page, setPage] = useState(0)
  const [selected, setSelected] = useState(null)
  const [confirmation, setConfirmation] = useState(null)
  const query = useExpense(id)
  const expense = query.data
  const candidate = expense?.status === 'DUPLICATE_CANDIDATE'
  const targets = useExpenseDuplicates(id, page, candidate)
  const target = targets.data?.content.find((row) => String(row.expenseId) === selected)
  const busy = action.isPending || query.isFetching || targets.isFetching
  return <section ref={ref} aria-label="중복 비용 확인" className="flex min-w-0 scroll-mt-40 flex-col gap-3 rounded-input border border-warning p-4">
    <div className="flex flex-wrap items-center justify-between gap-2"><h3 className="text-body font-bold">중복 비용 확인</h3><button className={reviewButton} disabled={busy} onClick={() => { action.clearFeedback(); query.refetch(); if (candidate) targets.refetch() }}>새로고침</button><button className={reviewButton} disabled={action.isPending} onClick={onClose}>중복 확인 닫기</button></div>
    <ReviewNotice action={action} target={`expense:${id}`} />
    {query.isError && <InlineError>{query.error.message}</InlineError>}
    {!expense && !query.isError && <p role="status">비용을 불러오고 있어요…</p>}
    {expense && <>
      <ExpenseFacts expense={expense} />
      {!candidate ? <p className="text-label text-ink-sub">현재 중복 확인 대기 상태가 아니에요.{expense.duplicateOfExpenseId ? ` 기존 비용 #${expense.duplicateOfExpenseId}에 합쳐 제외됐어요.` : ' 비용 목록에서 현재 상태를 확인해 주세요.'}</p> : <>
        <p className="text-caption text-ink-sub">서버가 찾은 기존 반영 비용이에요. 같은 지출이면 연결하고, 실제로 따로 쓴 비용이면 별개 비용으로 반영해 주세요. 확인 전에는 이 후보를 계산에 넣지 않아요.</p>
        {targets.isError && <InlineError>{targets.error.message}</InlineError>}
        {targets.isFetching && <p role="status" className="text-caption">중복 후보 조회 중…</p>}
        {targets.data?.content.length === 0 && <p className="text-label">현재 서버 중복 후보가 없어요. 별개 비용 또는 제외로 정리할 수 있어요.</p>}
        <fieldset disabled={busy || targets.isError} className="flex min-w-0 flex-col gap-2">
          <legend className="mb-2 text-label font-bold">같은 지출인 기존 비용 선택</legend>
          {targets.data?.content.map((row) => <label key={row.expenseId} className="flex min-w-0 items-start gap-3 rounded-input border border-line p-3">
            <input type="radio" name={`duplicate-${id}`} className="mt-1 shrink-0" value={row.expenseId} checked={selected === String(row.expenseId)} disabled={!canMergeExpenses(expense, row)} onChange={(e) => setSelected(e.target.value)} />
            <div className="min-w-0"><ExpenseFacts expense={row} />{!canMergeExpenses(expense, row) && <p className="text-caption text-warning">서로 다른 두 출금은 비용 한 건으로 합칠 수 없어요.</p>}</div>
          </label>)}
        </fieldset>
        <ReviewPageNav query={targets} page={page} onPage={(next) => { setPage(next); setSelected(null) }} label="중복 후보" disabled={action.isPending} />
        <div className="flex flex-wrap gap-2">
          <button className={reviewButton} disabled={busy || query.isError || targets.isError || !target || !canMergeExpenses(expense, target)} onClick={() => setConfirmation('SAME')}>같은 비용으로 연결</button>
          <button className={reviewButton} disabled={busy || query.isError} onClick={() => setConfirmation('SEPARATE')}>별개 비용으로 반영</button>
          <button className={reviewButton} disabled={busy || query.isError} onClick={() => action.run({ type: 'status', id, status: 'EXCLUDED' }, '이 비용을 계산에서 제외했어요. 원본 기록은 남아 있어요.')}>이 비용은 계산에서 제외</button>
        </div>
      </>}
    </>}
    <Modal open={Boolean(confirmation && candidate)} onOpenChange={(open) => { if (!open) setConfirmation(null) }} title={confirmation === 'SAME' ? '같은 비용으로 연결할까요?' : '별개 비용으로 반영할까요?'}
      description={confirmation === 'SAME' ? `비용 #${id}를 제외하고 기존 비용 #${target?.expenseId}에 근거를 연결해 한 번만 계산해요. 합친 기록은 직접 수정할 수 없어요.` : '기존 비용과 따로 발생한 지출로 확인하고 이 비용도 계산에 반영해요.'}
      confirmLoading={action.isPending} confirmDisabled={busy || query.isError || (confirmation === 'SAME' && (!target || targets.isError || !canMergeExpenses(expense, target)))} confirmLabel="확인하고 저장"
      onConfirm={() => action.run({ type: 'duplicate', id, input: confirmation === 'SAME' ? { decision: 'SAME', targetExpenseId: target.expenseId } : { decision: 'SEPARATE' } }, confirmation === 'SAME' ? '같은 비용으로 연결했어요. 비용은 한 번만 계산해요.' : '별개 비용으로 확인했어요. 이 비용도 계산에 반영돼요.')}>
      {expense && <ExpenseFacts expense={expense} />}
      {confirmation === 'SAME' && target && <ExpenseFacts expense={target} />}
      <InlineError>{action.feedbackTarget === `expense:${id}` ? action.error : ''}</InlineError>
    </Modal>
  </section>
}
