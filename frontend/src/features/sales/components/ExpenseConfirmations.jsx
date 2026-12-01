import { useState } from 'react'
import { EXPENSE_CATEGORIES, EXPENSE_CONFIRMATIONS } from '@/features/sales/expenseModel'
import { useExpenseConfirmations } from '@/features/sales/queries'
import { formatCalendarMonth, formatNotificationTime } from '@/utils/format'

function ConfirmationRow({ row, disabled, onSave }) {
  const [status, setStatus] = useState(row.status)
  const name = EXPENSE_CATEGORIES[row.category]
  return <div className="grid min-w-0 gap-2 border-t border-line py-3 sm:grid-cols-[1fr_12rem_auto] sm:items-center">
    <div><p className="text-label font-bold">{name} <span className="font-normal text-ink-sub">· {EXPENSE_CONFIRMATIONS[row.status]}</span></p>
      {row.confirmedAt && <p className="mt-1 text-caption text-ink-sub">{formatNotificationTime(row.confirmedAt)} 확인</p>}
    </div>
    <label className="min-w-0"><span className="sr-only">{name} 확인 상태</span>
      <select className="h-11 w-full rounded-input border border-line bg-surface-muted px-2 text-label" value={status} disabled={disabled} onChange={(e) => setStatus(e.target.value)}>
        {Object.entries(EXPENSE_CONFIRMATIONS).map(([code, label]) => <option key={code} value={code}>{label}</option>)}
      </select>
    </label>
    <button type="button" aria-label={`${name} 확인 상태 저장`} disabled={disabled || status === row.status} onClick={() => onSave(row.category, status)} className="min-h-11 rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-40">저장</button>
  </div>
}

export default function ExpenseConfirmations({ initialMonth, action, run }) {
  const [month, setMonth] = useState(initialMonth)
  const query = useExpenseConfirmations(month)
  const rows = query.data?.confirmations
  return <section aria-label="월별 비용 입력 확인" className="min-w-0 rounded-card border border-line p-4 sm:p-5">
    <h3 className="text-body font-bold">월별 비용 입력 확인</h3>
    <p className="mt-2 text-caption text-ink-sub">비용 입력을 마쳤다면 분류별로 확인해 주세요. 입력하지 않은 비용을 0원으로 보지 않아요. 양수 비용이 있으면 ‘해당 없음’으로 저장할 수 없어요.</p>
    <label className="my-3 flex min-w-0 flex-col gap-2 text-label font-bold">확인할 월
      <input className="h-11 min-w-0 max-w-full rounded-input border border-line bg-surface-muted px-3" type="month" min="0001-01" max="9999-12" value={month} onChange={(e) => setMonth(e.target.value)} disabled={action.isPending} />
    </label>
    {!/^(?!0000)\d{4}-(0[1-9]|1[0-2])$/.test(month) ? <p className="text-caption text-ink-sub">확인할 월을 올바르게 선택해 주세요.</p>
      : query.isError ? <p role="alert" className="text-label text-danger">{query.error.message} <button className="min-h-11 px-2 font-bold" onClick={() => query.refetch()}>다시 조회</button></p>
        : !rows ? <p role="status">확인 상태를 불러오고 있어요…</p>
          : rows.length !== 5 ? <p role="alert" className="text-danger">비용 확인 정보를 모두 받지 못했어요. 다시 조회해 주세요.</p>
            : <div aria-busy={query.isFetching}>{rows.map((row) => <ConfirmationRow key={`${month}:${row.category}:${row.status}:${row.confirmedAt ?? ''}`} row={row} disabled={action.isPending || query.isFetching}
              onSave={(category, status) => run({ type: 'confirm', month, category, status }, `${formatCalendarMonth(`${month}-01`)} ${EXPENSE_CATEGORIES[category]}: ${EXPENSE_CONFIRMATIONS[status]}으로 저장했어요.`)} />)}</div>}
    <p className="mt-3 text-caption text-ink-sub">비용을 추가·수정하거나 반영 상태를 바꾸면 해당 월의 확인이 풀려요. ‘입력 확인’은 모든 비용이 자동 수집됐다는 뜻은 아니에요.</p>
  </section>
}
