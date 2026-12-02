import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, H2, Hero, HeroLabel, HeroValue, P } from '@/components/common/ui'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import SalesCashflowCalendar from '@/features/sales/components/SalesCashflowCalendar'
import SalesCashflowTransactions from '@/features/sales/components/SalesCashflowTransactions'
import SalesTabs from '@/features/sales/components/SalesTabs'
import { useCashflow } from '@/features/sales/queries'
import { cashflowConnectionNotice, cashflowDayKnown, cashflowDayLabel, cashflowDefaultRange, cashflowMonthRange, cashflowMonthSelection } from '@/utils/cashflow'
import { formatCalendarDate, formatCashflowAmount, formatCashflowSyncedAt } from '@/utils/format'
import { formatSalesDate } from '@/features/sales/analytics'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/** 입출금 조회 (UF-17 5~6). 조회 성공·미연동·오류는 서버 응답으로 구분한다. */
export default function CashflowPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return (
    <Screen title="매출" back={false} tab wide>
      <SalesTabs />
      {!memberId ? <Card><P>로그인 후 입출금을 조회할 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
        : !storeId ? <Card><P>입출금을 조회할 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
          : <CashflowContent key={`${memberId}:${epoch}:${storeId}`} />}
      <P tone="mute" small>매출(판매일 기준)과 정산 입금(거래일 기준)은 따로 보여주고 합산하지 않아요. 순입출금은 예상 이익과 달라요.</P>
    </Screen>
  )
}

function CashflowContent() {
  const [range, setRange] = useState(cashflowDefaultRange)
  const [selected, setSelected] = useState(range.to)
  const [month, setMonth] = useState(range.to.slice(0, 7))
  const query = useCashflow(range)
  const changeRange = (next) => {
    setRange(next)
    setSelected(next.to)
    setMonth(next.to.slice(0, 7))
  }
  const changeMonth = (next) => {
    if (next < range.from.slice(0, 7) || next > range.to.slice(0, 7)) changeRange(cashflowMonthRange(next))
    else { setMonth(next); setSelected(cashflowMonthSelection(next, range)) }
  }
  const data = query.data
  const day = data?.days.find((record) => record.date === selected)
  const known = cashflowDayKnown(day)
  const notice = data ? cashflowConnectionNotice(data.connections) : ''
  const missing = data?.days.filter((record) => !cashflowDayKnown(record)).length ?? 0
  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <H2>입출금</H2>
        <SalesDateRange range={range} onChange={changeRange} cashflow />
      </div>
      {query.isLoading ? <Card><Spinner showLabel label="입출금을 불러오고 있어요" /></Card> : query.isError ? <Card tone="warn">
        <InlineError>{query.error.message}</InlineError>
        <button type="button" onClick={() => query.refetch()} className="min-h-11 rounded-input border border-line bg-white px-3 font-bold text-woori-deep">다시 조회</button>
      </Card> : data && <>
        {notice && <Card tone="amber"><P>{notice}</P><Link to="/settings/integrations" className="min-h-11 content-center font-bold text-woori-deep">연동 관리</Link></Card>}
        <Hero>
          <HeroLabel>{formatSalesDate(range.from, true)} – {formatSalesDate(range.to, true)} 순입출금</HeroLabel>
          <HeroValue size="text-[30px] break-all">{formatCashflowAmount(data.netAmount, true)}</HeroValue>
          <p className="break-words text-[13px] text-[#d9ebfa]">입금 {formatCashflowAmount(data.inAmount)} · 출금 {formatCashflowAmount(data.outAmount)}</p>
          <p className="text-caption text-[#d9ebfa]">{formatCashflowSyncedAt(data.syncedUntil)}</p>
          {data.netAmount == null && <p className="text-caption text-[#d9ebfa]">선택한 기간의 은행 거래를 아직 받지 못했어요. 0원이라는 뜻은 아니에요.{data.receivedFrom ? ' 이전 달로 이동해 수신된 거래를 확인해 주세요.' : ' 금융 연동 상태를 확인해 주세요.'}</p>}
          {missing > 0 && <p className="text-caption text-[#d9ebfa]">미수신 {missing}일이 있어요. 합계에는 수신된 날짜만 포함돼요.</p>}
        </Hero>
        <div className="grid min-w-0 items-start gap-4 md:grid-cols-2 lg:gap-6">
          <SalesCashflowCalendar data={data} range={range} month={month} onMonthChange={changeMonth} selected={selected} onSelect={setSelected} />
          <div className="grid min-w-0 gap-4" aria-live="polite">
            <Card tone="tint">
              <H2>{formatCalendarDate(selected)} 상세</H2>
              {known ? <dl className="grid gap-2">
                {[['입금', day.inAmount], ['출금', day.outAmount], ['순입출금', day.netAmount]].map(([label, amount]) => <div key={label} className="flex flex-wrap justify-between gap-2 text-label"><dt>{label}</dt><dd className="num ml-auto font-bold">{formatCashflowAmount(amount, label === '순입출금')}</dd></div>)}
              </dl> : <P>{cashflowDayLabel(day ?? { date: selected }, data)} · 입출금을 확인할 수 없어요.</P>}
            </Card>
            {known && <SalesCashflowTransactions key={`${range.from}:${range.to}:${selected}`} date={selected} />}
          </div>
        </div>
      </>}
    </>
  )
}
