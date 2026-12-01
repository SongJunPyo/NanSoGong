import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Bell, RefreshCw } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import HomeBriefing from '@/components/home/HomeBriefing'
import HomeCalendar from '@/components/home/HomeCalendar'
import StoreLine from '@/features/home/components/StoreLine'
import StoreSwitcher from '@/features/home/components/StoreSwitcher'
import HomeDate from '@/features/home/components/HomeDate'
import { useHome, useHomeBriefing, useHomeScope } from '@/features/home/queries'
import { homeComparisonLabel, homeSectionError, homeTimestamp } from '@/features/home/homeModel'
import { formatSalesCount, formatSalesRate, formatSalesWon, salesConnectionNotice, salesReceivedLabel } from '@/features/sales/salesModel'
import { weatherNow } from '@/features/weather/weatherView'
import { Skeleton } from '@/components/ui/loading'

/** 회원·세션·매장 변경 시 페이지·캘린더·펼친 상태까지 새로 시작한다. */
export default function HomePage() {
  const scope = useHomeScope()
  return <HomeContent key={`${scope.memberId}:${scope.sessionEpoch}:${scope.storeId}`} scope={scope} />
}

function HomeContent({ scope }) {
  const home = useHome()
  const [inventoryPage, setInventoryPage] = useState(0)
  const [receivingPage, setReceivingPage] = useState(0)
  const briefing = useHomeBriefing({ inventoryPage, inventorySize: 5, receivingPage, receivingSize: 5 })
  const data = home.isError ? null : home.data
  const sales = data?.sales.available ? data.sales.data : null
  const weather = data?.weather.available ? data.weather.data : null
  const w = weatherNow(weather)
  const connectionNotice = sales ? salesConnectionNotice(sales.connections) : ''
  const canRead = Boolean(scope.memberId && scope.storeId)

  return <Screen title="오늘의 매장 운영" eyebrow={<StoreSwitcher />} headerActions={<><HomeDate weather={weather} /><button type="button" disabled title="알림 기능은 연결 준비 중이에요" aria-label="알림 연결 준비 중" className="flex size-11 items-center justify-center text-ink-mute"><Bell size={22} /></button></>} back={false} settings tab wide compact>
    {!canRead ? <p className="rounded-card border border-line p-5 text-label text-ink-sub">{scope.memberId ? '매장을 먼저 선택해 주세요.' : '로그인 후 홈 정보를 확인할 수 있어요.'}</p>
      : <>
        <StoreLine />
        <div className="grid min-w-0 items-start gap-4 md:grid-cols-2 md:gap-x-8">
          <section aria-labelledby="home-sales-title" className="flex min-w-0 flex-col gap-2 rounded-card bg-woori-tint p-4 md:col-start-2 md:row-start-1">
            <div className="flex items-center gap-2"><h2 id="home-sales-title" className="text-h2 font-bold text-ink">오늘 매출</h2>
              <button type="button" onClick={() => home.refetch()} disabled={home.isFetching} aria-label="오늘 매출·날씨 새로고침" className="flex size-11 items-center justify-center rounded-lg text-ink-sub hover:bg-white/70 disabled:opacity-50"><RefreshCw size={18} className={home.isFetching ? 'animate-spin' : ''} /></button>
              <Link to="/sales" className="ml-auto inline-flex min-h-11 items-center text-label font-bold text-woori-deep">더보기 ›</Link>
            </div>
            {home.isPending ? <div role="status" aria-label="매출과 날씨를 불러오는 중이에요"><Skeleton className="h-10 w-3/5" /></div>
              : home.isError ? <p role="alert" className="text-label text-danger">{home.error.message}</p>
                : <>
                  {!data.sales.available ? <p role="alert" className="text-label text-danger">{homeSectionError(data.sales, '매출을 확인하지 못했어요.')}</p>
                    : <>
                      <p className="num text-[32px] font-bold text-ink">{formatSalesWon(sales.totals.salesAmount)}</p>
                      <p className="text-label text-ink-sub">주문 {formatSalesCount(sales.totals.orderCount)}</p>
                      {sales.totals.salesAmount == null && <p className="text-caption text-ink-sub">오늘 매출 자료를 아직 받지 못했어요. 0원이라는 뜻은 아니에요.</p>}
                      <p className="text-caption text-ink-sub">{homeComparisonLabel(sales)}{sales.comparison ? ` · 차이 ${formatSalesRate(sales.comparison.salesAmount)}` : ''}</p>
                      <p className="text-caption text-ink-sub">{salesReceivedLabel(sales)}</p>
                      {connectionNotice && <p className="text-caption text-amber-800">{connectionNotice} <Link to="/settings/integrations" className="font-bold underline">연동 관리</Link></p>}
                    </>}
                  <div className="mt-1 border-t border-woori-blue/15 pt-3">
                    <h3 className="text-label font-bold text-ink">매장 주소 기준 날씨 예보</h3>
                    {!data.weather.available ? <p role="alert" className="mt-1 text-caption text-danger">{homeSectionError(data.weather, '날씨를 확인하지 못했어요.')} <Link to="/settings/store" className="underline">매장 주소 확인</Link></p>
                      : w ? <><p className="mt-1 text-label text-ink">{w.mock ? '시연 날씨' : '기상청 예보'} · {w.label} {w.temp}{w.rain != null ? ` · 강수확률 ${w.rain}%` : ''}</p><p className="mt-1 text-caption text-ink-sub">예보 시각: {homeTimestamp(weather.forecast.forecastAt)} · 발표: {homeTimestamp(weather.forecast.issuedAt)}</p><p className="mt-1 text-caption text-ink-sub">예보 수집: {homeTimestamp(weather.forecast.fetchedAt)}</p>{w.mock && <p className="mt-1 text-caption text-amber-800">시연 데이터이며 실제 날씨가 아니에요.</p>}</>
                        : <p className="text-caption text-ink-sub">예보 값이 없어요.</p>}
                  </div>
                  <p className="mt-1 text-[11px] text-ink-sub">홈 조회 · {homeTimestamp(data.fetchedAt)}</p>
                </>}
          </section>
          <div className="min-w-0 md:col-start-1 md:row-span-2 md:row-start-1"><HomeBriefing query={briefing} onInventoryPage={setInventoryPage} onReceivingPage={setReceivingPage} /></div>
          <div className="min-w-0 md:col-start-2 md:row-start-2"><HomeCalendar /></div>
        </div>
      </>}
  </Screen>
}
