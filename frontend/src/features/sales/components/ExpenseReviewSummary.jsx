import { Link } from 'react-router-dom'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { InlineError } from '@/components/ui/inline-error'
import { useExpenseBanks, useExpenses } from '../queries'
import { cashflowDefaultRange } from '@/utils/cashflow'
import { reviewButton } from './ExpenseReviewParts'

function ReviewCounts() {
  const range = cashflowDefaultRange()
  const banks = useExpenseBanks(range)
  const duplicates = useExpenses({ ...range, status: 'DUPLICATE_CANDIDATE' })
  return <>
    <p className="text-caption text-ink-sub">{range.from} ~ {range.to} · 출금일 / 비용 적용 기간 기준</p>
    <p className="text-label">받은 출금 {banks.data && !banks.isError ? `${banks.data.totalElements}건` : '—'} · 중복 확인 대기 {duplicates.data && !duplicates.isError ? `${duplicates.data.totalElements}건` : '—'}</p>
    {(banks.isFetching || duplicates.isFetching) && <p role="status" className="text-caption">거래 확인 현황 조회 중…</p>}
    <InlineError>{banks.error?.message || duplicates.error?.message}</InlineError>
    {(banks.isError || duplicates.isError) && <button className={reviewButton} disabled={banks.isFetching || duplicates.isFetching} onClick={() => { banks.refetch(); duplicates.refetch() }}>거래 현황 다시 조회</button>}
    <p className="text-caption text-ink-sub">받은 출금에는 확인한 거래도 포함돼요. 분류 저장과 비용 등록·연결은 별개이며, 중복 확인 전 후보는 계산에 넣지 않아요.</p>
    <Link className={reviewButton} to={`/sales/costs/classify?${new URLSearchParams(range)}`}>거래 분류 · 중복 확인하기</Link>
  </>
}

export default function ExpenseReviewSummary() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const epoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return <section aria-label="거래 분류 및 중복 확인" className="flex min-w-0 flex-col gap-3 rounded-card border border-line bg-warning-bg p-4 sm:p-5">
    <h3 className="text-body font-bold">거래 분류 · 중복 확인</h3>
    {memberId && storeId ? <ReviewCounts key={`${memberId}:${epoch}:${storeId}`} /> : <p className="text-label text-ink-sub">로그인 후 매장을 선택하면 받은 거래를 확인할 수 있어요.</p>}
    <Link className={reviewButton} to="/sales/costs/new">운영 비용 직접 추가하기</Link>
  </section>
}
