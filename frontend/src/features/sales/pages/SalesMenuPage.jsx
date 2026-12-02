import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, H2, P, Segmented } from '@/components/common/ui'
import { SegmentedControl } from '@/components/ui/segmented-control'
import { SALES_TAB_LABELS, SALES_TABS } from '@/features/sales/constants'
import { useMenuAnalysis } from '@/features/menu/queries'
import { EXCLUDED_REASON_LABEL, changeText } from '@/features/menu/menuModel'
import { MENU_SALES_PERIODS, menuSalesEmptyMessage, menuSalesQuantity, menuSalesRange } from '@/features/sales/menuSalesModel'
import { formatSalesDate } from '@/features/sales/analytics'
import { formatCashflowSyncedAt } from '@/utils/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/** 기존 메뉴 분석과 같은 서버 결과를 사용한다. 매장·로그인이 바뀌면 기간도 초기화한다. */
export default function SalesMenuPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <Screen title="매출" back={false} tab wide>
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
    <div className="grid gap-3 xl:grid-cols-[1fr_minmax(0,24rem)_1fr] xl:items-center">
      <div className="mx-auto w-full md:max-w-sm xl:col-start-2"><Segmented items={SALES_TAB_LABELS} active={0} links={SALES_TABS} /></div>
      <div className="w-full md:w-52 md:justify-self-end"><SegmentedControl label="기간" size="sm" value={period} onChange={selectPeriod} items={MENU_SALES_PERIODS} /></div>
    </div>
    <div className="flex flex-wrap items-center justify-between gap-2">
      <div><H2>메뉴별 판매</H2><P tone="mute" small>일·주·월은 어제까지 최근 1·7·28일이에요.</P><P tone="mute" small>분석 {formatSalesDate(range.from, true)} – {formatSalesDate(range.to, true)}</P></div>
      <button type="button" disabled={query.isFetching} aria-busy={query.isFetching} onClick={refresh} className="min-h-11 rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-50">{query.isFetching ? '새로고침 중…' : '새로고침'}</button>
    </div>
    {query.isError && <Card tone="warn"><p role="alert" className="text-label text-danger">{query.error.message}{data && ' · 이전 조회 결과를 표시하고 있어요.'}</p><button type="button" disabled={query.isFetching} onClick={refresh} className="min-h-11 self-start rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-50">다시 불러오기</button></Card>}
    {!data && !query.isError && <p role="status" className="py-8 text-center text-label text-ink-sub">메뉴별 판매를 불러오고 있어요…</p>}
    {data && <div aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-4">
      <P tone="mute" small>비교 {formatSalesDate(data.previousFrom, true)} – {formatSalesDate(data.previousTo, true)} · 바로 앞 같은 길이의 기간과 비교해요.</P>
      {(!data.received || !data.previousReceived) && <Card tone="amber"><p role="status" className="text-label font-bold text-ink">{!data.received ? '분석 기간' : '비교 기간'}의 판매 자료를 다 받지 못했어요.</p><P tone="mute" small>받지 못한 날은 판매 0이 아니라 확인 불가예요. 두 기간을 모두 받아야 인기·부진을 판단할 수 있어요.</P></Card>}
      <div className="grid min-w-0 items-start gap-4 md:grid-cols-2 lg:gap-6">
        <Card><H2>인기 메뉴</H2><Ranking rows={data.popular} emptyMessage={menuSalesEmptyMessage(data, 'popular')} /></Card>
        <Card tone="warn"><H2>부진 메뉴</H2><Ranking rows={data.poor} emptyMessage={menuSalesEmptyMessage(data, 'poor')} /><P tone="ink" small>부진 메뉴는 메뉴 화면의 AI 추천 › 메뉴 개선에서 바꿀 방법을 볼 수 있어요.</P></Card>
      </div>
      <Card tone="line">
        <details><summary className="min-h-11 cursor-pointer content-center text-label font-bold text-ink">전체 메뉴 판매·판단 제외 사유 ({data.menus.length}개)</summary>
          <ul className="divide-y divide-line">{data.menus.map((row) => <li key={row.menuId} className="py-3"><p className="break-words text-label font-bold text-ink">{row.name}</p><p className="mt-1 text-caption text-ink-sub">현재 판매 {menuSalesQuantity(row.quantity)} · 비교 판매 {menuSalesQuantity(row.previousQuantity)} · {changeText(row.changeRate)}</p>{row.excludedReason && <p className="mt-1 text-caption text-ink-sub">판단 제외: {EXCLUDED_REASON_LABEL[row.excludedReason] ?? '판단 기준 확인 필요'}</p>}</li>)}</ul>
          {!data.menus.length && <P tone="mute" small>분석할 메뉴가 없어요. 메뉴 등록과 POS 메뉴 연결을 확인해 주세요.</P>}
        </details>
        {data.unlinked.length > 0 && <P tone="mute" small>앱 메뉴에 미연결·제외된 POS 판매 {data.unlinked.length}개는 인기·부진 집계에 포함되지 않아요. <Link to="/settings/integrations/pos-menus" className="font-bold text-woori-deep underline">POS 메뉴 연결 확인</Link></P>}
      </Card>
      <P tone="mute" small>POS 판매 자료: {data.receivedFrom ? `${formatSalesDate(data.receivedFrom, true)}부터` : '수신 범위 확인 불가'} · 마지막 수신 {formatCashflowSyncedAt(data.syncedUntil)}<br />인기·부진은 메뉴 분석 화면과 같은 기준이에요. 증감은 판매 수량의 변화율이며, 비교 불가는 0%가 아니에요.</P>
    </div>}
  </>
}

function Ranking({ rows, emptyMessage }) {
  return rows.length ? <ol className="divide-y divide-line">{rows.map((row) => <li key={row.menuId} className="py-3"><p className="break-words text-label font-bold text-ink">{row.name}</p><p className="mt-1 text-label text-ink-sub">{row.rank != null && `전체 판매량 ${row.rank}위 · `}{menuSalesQuantity(row.quantity)} · {changeText(row.changeRate)}</p></li>)}</ol> : <P tone="mute" small>{emptyMessage}</P>
}
