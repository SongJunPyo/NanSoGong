import { useEffect, useRef } from 'react'
import { InlineError } from '@/components/ui/inline-error'
import { EXPENSE_ALLOCATIONS, EXPENSE_CATEGORIES, EXPENSE_STATUSES, formatExpenseAmount } from '../expenseModel'

export const reviewField = 'h-11 w-full min-w-0 rounded-input border border-line bg-surface-muted px-3 text-label disabled:opacity-50'
export const reviewButton = 'min-h-11 rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-40'

export function ReviewNotice({ action, target }) {
  const ref = useRef(null)
  const visible = target === undefined || target === action.feedbackTarget
  useEffect(() => {
    if (visible && (action.notice || action.error)) ref.current?.scrollIntoView({ block: 'nearest', behavior: 'auto' })
  }, [visible, action.notice, action.error])
  return <div ref={ref} aria-live="polite" className="scroll-mt-40 scroll-mb-[calc(112px+env(safe-area-inset-bottom))]">
    {visible && action.notice && <p role="status" className="rounded-input bg-woori-tint p-3 text-label text-woori-deep">{action.notice}</p>}
    <InlineError>{visible ? action.error : ''}</InlineError>
    {visible && action.isPending && <p role="status" className="text-label text-woori-deep">저장 결과를 확인하고 있어요…</p>}
  </div>
}

export function ReviewPageNav({ query, page, onPage, label, disabled = false }) {
  return query.data ? <nav aria-label={`${label} 페이지`} className="flex items-center justify-between gap-2 text-label">
    <button className={reviewButton} disabled={disabled || page === 0 || query.isFetching} onClick={() => onPage(page - 1)}>이전</button>
    <span>{query.data.totalPages ? `${page + 1} / ${query.data.totalPages}` : '0 / 0'}</span>
    <button className={reviewButton} disabled={disabled || query.data.last || query.isFetching} onClick={() => onPage(page + 1)}>다음</button>
  </nav> : null
}

export function ExpenseFacts({ expense }) {
  return <div className="flex min-w-0 flex-col gap-1 text-caption text-ink-sub">
    <p className="font-bold text-ink">비용 #{expense.expenseId} · {EXPENSE_CATEGORIES[expense.category]} · {formatExpenseAmount(expense.amount)}</p>
    <p>{expense.periodStart} ~ {expense.periodEnd} · {EXPENSE_ALLOCATIONS[expense.allocation]}</p>
    <p>{EXPENSE_STATUSES[expense.status]} · {expense.source === 'BANK' ? '금융 거래에서 등록' : '직접 등록'}{expense.bankTransactionId != null ? ` · 출금 #${expense.bankTransactionId}` : ''}</p>
    {expense.memo && <p className="break-words">{expense.memo}</p>}
  </div>
}
