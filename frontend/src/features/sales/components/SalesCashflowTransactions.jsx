import { useState } from 'react'
import { Card, H2, P } from '@/components/common/ui'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import { useCashTransactions } from '@/features/sales/queries'
import { CASHFLOW_CATEGORIES } from '@/utils/cashflow'
import { formatCashflowAmount, formatCashflowTime } from '@/utils/format'

export default function SalesCashflowTransactions({ date }) {
  const [page, setPage] = useState(0)
  const query = useCashTransactions(date, page, true)
  // Spring Page의 기본 직렬화와 Page DTO 직렬화를 모두 읽는다.
  const pagination = query.data?.page ?? query.data
  const totalPages = pagination?.totalPages ?? 0
  return (
    <Card tone="line" gap="gap-4">
      <H2>거래 내역</H2>
      {query.isLoading ? <Spinner showLabel label="거래 내역을 불러오고 있어요" /> : query.isError ? <>
        <InlineError>{query.error.message}</InlineError>
        <button type="button" onClick={() => query.refetch()} className="min-h-11 rounded-input border border-line px-3 font-bold text-woori-deep">다시 조회</button>
      </> : query.data && <>
        {query.data.content.length ? <ul className="divide-y divide-line">
          {query.data.content.map((transaction) => (
            <li key={transaction.id} className="flex min-w-0 flex-wrap items-start justify-between gap-2 py-3 first:pt-0">
              <div className="min-w-0 flex-1 basis-40">
                <p className="break-words text-label font-medium text-ink">{transaction.description || '거래 내용 없음'}</p>
                <p className={`mt-1 text-caption ${transaction.category === 'NEEDS_CHECK' ? 'font-bold text-warning' : 'text-ink-sub'}`}>
                  {CASHFLOW_CATEGORIES[transaction.category] ?? '확인 필요'}
                  {transaction.timePrecision === 'TIME' && <> · {formatCashflowTime(transaction.txnAt)}</>}
                </p>
                <p className="mt-1 break-words text-caption text-ink-mute">{[transaction.account?.alias, transaction.account?.institutionName, transaction.account?.accountMask].filter(Boolean).join(' · ')}</p>
              </div>
              <span className={`num ml-auto text-right text-label font-bold ${transaction.direction === 'IN' ? 'text-woori-deep' : 'text-danger'}`}>
                {transaction.direction === 'IN' ? '+' : '−'}{formatCashflowAmount(transaction.amount)}
              </span>
            </li>
          ))}
        </ul> : <P>이 날짜에는 수신된 거래 내역이 없어요.</P>}
        {totalPages > 1 && <nav aria-label="거래 내역 페이지" className="flex items-center justify-between gap-2">
          <button type="button" disabled={page === 0 || query.isFetching} onClick={() => setPage((value) => value - 1)} className="min-h-11 rounded-input border border-line px-4 text-label font-bold disabled:opacity-30">이전</button>
          <span className="text-caption text-ink-sub">{page + 1} / {totalPages}</span>
          <button type="button" disabled={page + 1 >= totalPages || query.isFetching} onClick={() => setPage((value) => value + 1)} className="min-h-11 rounded-input border border-line px-4 text-label font-bold disabled:opacity-30">다음</button>
        </nav>}
      </>}
    </Card>
  )
}
