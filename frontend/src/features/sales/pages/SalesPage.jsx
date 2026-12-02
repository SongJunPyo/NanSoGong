import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ArrowLeftRight, ArrowUpRight } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, P } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { salesDateRangeLabel } from '@/features/sales/analytics'
import { useSalesPeriod } from '@/features/sales/queries'
import {
  SALES_PRESETS, formatSalesChangeAmount, formatSalesCount, formatSalesRate, formatSalesWon,
  salesChangeDirection, salesComparisonRange, salesConnectionNotice, salesDefaultGroupBy, salesPresetRange, salesReceivedLabel, salesTrendNotice,
} from '@/features/sales/salesModel'
import SalesTabs from '@/features/sales/components/SalesTabs'
import SalesTrend from '@/features/sales/components/SalesTrend'
import SalesCalendar from '@/features/sales/components/SalesCalendar'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import SalesViewControl from '@/features/sales/components/SalesViewControl'
import SalesLoading from '@/features/sales/components/SalesLoading'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { todayDateKey } from '@/utils/format'

/** 매출 현황 (UF-17 1 ~ 4단계). 회원 · 세션 · 매장이 바뀌면 기간 · 선택 상태를 처음으로 되돌린다. */
export default function SalesPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return (
    <Screen title="매출" back={false} tab wide compact>
      <SalesTabs />
      {!memberId ? <Card><P>로그인 후 매출을 조회할 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
        : !storeId ? <Card><P>매출을 조회할 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
          : <SalesContent key={`${memberId}:${epoch}:${storeId}`} />}
      <p className="text-caption leading-relaxed text-ink-sub">매출은 POS 판매일 기준이고, 입출금(금융 거래일 기준)과 합산하지 않아요. 나중에 들어온 취소는 원래 판매일 매출에서 빠져서 지난 숫자가 바뀔 수 있어요.</p>
    </Screen>
  )
}

function SalesContent() {
  const [preset, setPreset] = useState('month')
  const [range, setRange] = useState(() => salesPresetRange('month', todayDateKey()))
  const [groupBy, setGroupBy] = useState(() => salesDefaultGroupBy(range, 'month'))
  const compare = salesComparisonRange(range, preset)
  const requestedGroup = salesTrendNotice(range, groupBy, preset) ? salesDefaultGroupBy(range, preset) : groupBy
  const query = useSalesPeriod({ ...range, groupBy: requestedGroup, compareFrom: compare.from, compareTo: compare.to })
  const data = query.data
  const changeRange = (next, nextPreset) => {
    setPreset(nextPreset)
    setRange(next)
    setGroupBy(salesDefaultGroupBy(next, nextPreset))
  }

  return (
    <>
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div><h2 className="text-h2 font-bold text-ink">매출 현황</h2><p className="mt-1 text-label text-ink-sub">얼마나 팔렸는지, 언제 바빴는지 확인해요.</p></div>
        <Link to="/sales/cashflow" className="inline-flex min-h-11 items-center justify-center gap-2 rounded-input border border-line bg-white px-4 text-label font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">
          <ArrowLeftRight size={17} aria-hidden="true" />입출금 보기
        </Link>
      </div>
      {query.isFetching && <SalesLoading compact label="선택한 기간의 매출을 조회 중이에요" />}
      <div className="flex flex-wrap items-center gap-2">
        <div className="w-full sm:w-72">
          <SalesViewControl label="조회 기간" value={preset} onChange={(value) => changeRange(salesPresetRange(value, todayDateKey()), value)} items={SALES_PRESETS} />
        </div>
        <SalesDateRange range={range} onChange={(next) => changeRange(next, 'custom')} />
      </div>
      {query.isError ? <Card tone="warn">
        <InlineError>{query.error.message}</InlineError>
        <button type="button" onClick={() => query.refetch()} className="min-h-11 self-start rounded-input border border-line bg-white px-3 font-bold text-woori-deep">다시 조회</button>
      </Card> : <>
        {data && salesConnectionNotice(data.connections) && <Card tone="amber"><P>{salesConnectionNotice(data.connections)}</P><Link to="/settings/integrations" className="min-h-11 content-center font-bold text-woori-deep">연동 관리</Link></Card>}
        <SalesHero data={data} range={range} loading={query.isLoading} />
        <div className="grid min-w-0 items-start gap-4 xl:grid-cols-[1.15fr_1fr]">
          <SalesTrend data={data} range={range} preset={preset} groupBy={groupBy} onGroupByChange={setGroupBy} loading={query.isLoading} />
          <SalesCalendar key={range.to.slice(0, 7)} initialMonth={range.to.slice(0, 7)} showStatus={false} />
        </div>
      </>}
    </>
  )
}

function SalesHero({ data, range, loading }) {
  const totals = data?.totals
  const comparison = data?.comparison
  const direction = salesChangeDirection(comparison?.salesAmount)
  const value = (formatted) => (loading ? '…' : formatted)
  return (
    <section aria-label="매출 요약" aria-busy={loading} className="bg-hero grid gap-4 rounded-hero px-5 py-4 text-white sm:grid-cols-[1.5fr_1fr_1fr] sm:items-center lg:grid-cols-[1.5fr_1fr_1fr_1.3fr]">
      <div>
        <h3 className="text-caption font-medium text-[#d9ebfa]">총 매출 · {salesDateRangeLabel(range)}</h3>
        <p className="num mt-1 text-[28px] leading-tight font-bold lg:text-[32px]">{value(formatSalesWon(totals?.salesAmount))}</p>
        <p className="mt-1 text-caption text-[#d9ebfa]">{data ? salesReceivedLabel(data) : '매장(POS) 판매'}</p>
      </div>
      <dl className="grid grid-cols-2 gap-x-4 gap-y-3 sm:col-span-2 lg:col-span-2">
        {[['주문 수', formatSalesCount(totals?.orderCount)], ['객단가', formatSalesWon(totals?.averageOrderValue)],
          ['할인액', formatSalesWon(totals?.discountAmount)], ['취소액', formatSalesWon(totals?.canceledAmount)]].map(([label, text]) => (
          <div key={label} className="border-l border-white/25 pl-4"><dt className="text-caption text-[#d9ebfa]">{label}</dt><dd className="num mt-1 text-lg font-bold">{value(text)}</dd></div>
        ))}
      </dl>
      <div className="sm:col-span-3 lg:col-span-1 lg:justify-self-end">
        <p className="inline-flex items-center gap-1 rounded-lg bg-white/15 px-2.5 py-1.5 text-label font-bold">
          {direction !== 0 && <ArrowUpRight size={17} aria-hidden="true" className={direction < 0 ? 'rotate-90' : undefined} />}
          {value(formatSalesRate(comparison?.salesAmount))}
          {!loading && formatSalesChangeAmount(comparison?.salesAmount) && <span className="num ml-1 font-medium">{formatSalesChangeAmount(comparison.salesAmount)}</span>}
        </p>
        {comparison && <p className="mt-1 text-caption text-[#d9ebfa]">{salesDateRangeLabel(comparison)} 매출 {formatSalesWon(comparison.totals.salesAmount)} 대비</p>}
      </div>
    </section>
  )
}
