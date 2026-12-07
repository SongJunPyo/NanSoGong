import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, H2, P } from '@/components/common/ui'
import { SegmentedControl } from '@/components/ui/segmented-control'
import FinanceTabs from '@/features/finance/components/FinanceTabs'
import { useMenuAnalysis } from '@/features/menu/queries'
import { MENU_SALES_PERIODS, menuSalesRange } from '@/features/sales/menuSalesModel'
import { formatSalesDate } from '@/features/sales/analytics'
import MenuSalesTable from '../components/MenuSalesTable'
import { formatCashflowSyncedAt } from '@/utils/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/** 기존 메뉴 분석과 같은 서버 결과를 사용한다. 매장·로그인이 바뀌면 기간도 초기화한다. */
export default function SalesMenuPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <Screen title="금융" back={false} tab wide>
    <FinanceTabs />
    {!memberId ? <Card><P>로그인 후 메뉴별 판매를 조회할 수 있어요.</P><Link to="/login">로그인하기</Link></Card>
      : !storeId ? <Card><P>메뉴별 판매를 조회할 매장을 선택해 주세요.</P><Link to="/">홈에서 매장 선택</Link></Card>
        : <SalesMenuContent key={`${memberId}:${epoch}:${storeId}`} />}
  </Screen>
}

function SalesMenuContent() {
  const [period, setPeriod] = useState('week')
  const [range, setRange] = useState(() => menuSalesRange('week'))
  const query = useMenuAnalysis(range, 'ALL')
  const data = query.data
  const selectPeriod = (value) => { setPeriod(value); setRange(menuSalesRange(value)) }
  const refresh = () => {
    const next = menuSalesRange(period)
    if (next.from !== range.from || next.to !== range.to) setRange(next)
    else query.refetch()
  }

  return <>
    <div className="flex justify-end">
      <div className="w-full md:w-52 md:justify-self-end"><SegmentedControl label="기간" size="sm" value={period} onChange={selectPeriod} items={MENU_SALES_PERIODS} /></div>
    </div>
    <div className="flex flex-wrap items-center justify-between gap-2">
      <div><H2>메뉴 판매</H2><P tone="mute" small>일·주·월은 어제까지 최근 1·7·28일이에요.</P><P tone="mute" small>분석 {formatSalesDate(range.from, true)} – {formatSalesDate(range.to, true)}</P></div>
      <button type="button" disabled={query.isFetching} aria-busy={query.isFetching} onClick={refresh} className="min-h-11 rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-50">{query.isFetching ? '새로고침 중…' : '새로고침'}</button>
    </div>
    {query.isError && <Card tone="warn"><p role="alert" className="text-label text-danger">{query.error.message}{data && ' · 이전 조회 결과를 표시하고 있어요.'}</p><button type="button" disabled={query.isFetching} onClick={refresh} className="min-h-11 self-start rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-50">다시 불러오기</button></Card>}
    {!data && !query.isError && <p role="status" className="py-8 text-center text-label text-ink-sub">메뉴별 판매를 불러오고 있어요…</p>}
    {data && <div aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-4">
      <P tone="mute" small>비교 {formatSalesDate(data.previousFrom, true)} – {formatSalesDate(data.previousTo, true)} · 바로 앞 같은 길이의 기간과 비교해요.</P>
      {(!data.received || !data.previousReceived) && <Card tone="amber"><p role="status" className="text-label font-bold text-ink">{!data.received ? '분석 기간' : '비교 기간'}의 판매 자료를 다 받지 못했어요.</p><P tone="mute" small>받지 못한 날은 판매 0이 아니라 확인 불가예요. 두 기간을 모두 받아야 인기·부진을 판단할 수 있어요.</P></Card>}
      <MenuSalesTable key={`${range.from}:${range.to}`} rows={data.menus} />
      <P tone="mute" small>POS 판매 자료: {data.receivedFrom ? `${formatSalesDate(data.receivedFrom, true)}부터` : '수신 범위 확인 불가'} · 마지막 수신 {formatCashflowSyncedAt(data.syncedUntil)}<br />인기·부진은 메뉴 분석 화면과 같은 기준이에요. 증감은 판매 수량의 변화율이며, 비교 불가는 0%가 아니에요.</P>
    </div>}
  </>
}
