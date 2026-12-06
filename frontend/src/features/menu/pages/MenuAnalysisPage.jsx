import { useState } from 'react'
import { Link } from 'react-router-dom'
import { RefreshCw } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, H2, Pill } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { useMenuAnalysis } from '@/features/menu/queries'
import { GROUPS, daysBetween, recentRange } from '@/features/menu/menuModel'
import { won } from '@/lib/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import MenuTabs from '@/features/menu/components/MenuTabs'
import MenuViewControl from '@/features/menu/components/MenuViewControl'
import MenuImproveSection from '@/features/menu/components/MenuImproveSection'
import MenuSalesTable from '@/features/sales/components/MenuSalesTable'
import { MenuSelect, MenuTextField } from '@/features/menu/components/MenuFields'

const dot = (date) => date ? date.slice(5).replace('-', '.') : '—'
const amount = (value, unit) => value == null ? '확인 불가' : won(Math.round(Number(value))) + unit

/**
 * 메뉴 분석 (UF-16 1단계): 서버가 POS 판매를 지금 메뉴 연결로 묶어 계산한 판매량 · 매출 · 증감 · 인기 · 부진을 그대로 보여 준다.
 * 받지 못한 날(null)은 0으로 보이지 않고 '확인 불가'로 둔다.
 */
export default function MenuAnalysisPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <MenuAnalysisContent key={`${memberId}:${epoch}:${storeId}`} />   // 매장이 바뀌면 기간 · 분류 · 펼침을 처음부터
}

function MenuAnalysisContent() {
  const [group, setGroup] = useState('ALL')
  const [period, setPeriod] = useState('7')
  const [range, setRange] = useState(() => recentRange(7))
  const [draft, setDraft] = useState(range)
  const [periodError, setPeriodError] = useState('')
  const [refreshing, setRefreshing] = useState(false)
  const query = useMenuAnalysis(range, group)
  const data = query.data
  const refresh = async () => {
    if (refreshing) return
    setRefreshing(true)
    try {
      const result = await query.refetch()
      if (result.isError) toast(`판매 자료를 불러오지 못했어요. ${result.error?.message ?? ''}`.trim(), { tone: 'error' })
      else toast('판매 자료를 새로 불러왔어요')
    } finally { setRefreshing(false) }
  }
  const selectPeriod = (value) => {
    setPeriod(value); setPeriodError('')
    if (value !== 'custom') { const next = recentRange(Number(value)); setRange(next); setDraft(next) }
  }
  const applyRange = () => {
    if (!draft.from || !draft.to || draft.from > draft.to || daysBetween(draft.from, draft.to) > 366) { setPeriodError('시작일과 종료일을 1~366일 범위로 선택해 주세요.'); return }
    setRange({ ...draft }); setPeriodError('')
  }
  const rows = data?.menus ?? []
  const first = rows.find((row) => row.rank === 1 && row.quantity > 0)

  return (
    <Screen title="메뉴" back={false} tab wide compact>
      <MenuTabs />
      <div className="rounded-card border border-woori-blue/20 bg-woori-tint p-4 sm:p-5"><MenuImproveSection /></div>
      <div className="flex flex-wrap items-start justify-between gap-3"><div><h2 className="text-h2 font-bold text-ink">메뉴 판매</h2></div><button type="button" disabled={refreshing} aria-busy={refreshing} onClick={refresh} className="inline-flex min-h-11 items-center gap-2 rounded-input border border-line px-3 text-label font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue disabled:opacity-70"><RefreshCw size={15} aria-hidden="true" className={refreshing ? 'animate-spin' : ''} />{refreshing ? '새로고침 중…' : '새로고침'}</button></div>
      <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
        <div className="flex flex-wrap items-end justify-between gap-3"><div className="w-full max-w-xs"><MenuViewControl label="메뉴 분석 분류" value={group} onChange={(value) => { setGroup(value) }} items={GROUPS} /></div><div className="w-full sm:w-48"><MenuSelect label="분석 기간" value={period} onChange={(event) => selectPeriod(event.target.value)}><option value="7">최근 7일</option><option value="14">최근 14일</option><option value="28">최근 28일</option><option value="custom">기간 직접 지정</option></MenuSelect></div></div>
        {period === 'custom' && <div className="flex flex-wrap items-end gap-3"><MenuTextField label="분석 시작일" type="date" value={draft.from} onChange={(event) => setDraft({ ...draft, from: event.target.value })} /><MenuTextField label="분석 종료일" type="date" value={draft.to} onChange={(event) => setDraft({ ...draft, to: event.target.value })} /><button type="button" onClick={applyRange} className="h-11 rounded-input bg-woori-deep px-4 text-label font-bold text-white">기간 적용</button></div>}
        {periodError && <p role="alert" className="text-caption text-danger">{periodError}</p>}
        <p className="text-caption text-ink-sub">분석 {dot(range.from)}–{dot(range.to)}{data ? ' · 비교 ' + dot(data.previousFrom) + '–' + dot(data.previousTo) : ''} · 어제까지의 판매 기준</p>
        {group !== 'ALL' && <p className="text-caption text-ink-sub">상위 분류는 메뉴 관리에서 등록한 카테고리로 나눠요. 분류를 등록하지 않은 카테고리의 메뉴와 POS 미연결 판매는 전체에서만 보여요.</p>}
      </Card>
      {query.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{query.error.message}</p><button type="button" onClick={() => query.refetch()} className="min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-woori-deep">다시 불러오기</button></Card> : query.isPending ? <SkeletonCard lines={7} /> : <div aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-4">
        {(!data.received || !data.previousReceived) && <Card tone="amber" gap="gap-1" pad="p-4"><p className="text-label font-bold text-ink">{!data.received ? '분석 기간의 판매 자료를 다 받지 못했어요' : '비교 기간의 판매 자료를 다 받지 못했어요'}</p><p className="text-caption text-ink-sub">받지 못한 날은 판매 0이 아니라 확인 불가예요. 증감률과 인기 · 부진 판단은 두 기간을 모두 받았을 때만 계산해요.{data.receivedFrom ? ` 판매 자료는 ${data.receivedFrom}부터 있어요.` : ''}</p></Card>}
        <dl className="grid grid-cols-2 gap-3 sm:grid-cols-3">
          {[['선택 분류 매출', amount(data.totalRevenue, '원')], ['판매 수량', amount(data.totalQuantity, '개')], ['판매 수량 1위', first?.name ?? '자료 없음']].map(([label, value], index) => <div key={label} className={`min-w-0 rounded-card p-4 ${index === 2 ? 'col-span-2 sm:col-span-1' : ''} ${index === 0 ? 'bg-hero text-white' : 'border border-line bg-white'}`}><dt className={`text-caption ${index === 0 ? 'text-[#d9ebfa]' : 'text-ink-sub'}`}>{label}</dt><dd className={`num mt-2 text-[18px] font-bold sm:text-xl ${index === 0 ? 'text-white' : 'text-ink'}`}>{value}</dd></div>)}
        </dl>
        <MenuSalesTable key={`${group}:${range.from}:${range.to}`} rows={rows} />
        {data.unlinked.length > 0 && <Card tone="line" gap="gap-3" pad="p-4 sm:p-5">
          <H2>앱 메뉴에 연결되지 않은 POS 판매</H2>
          <Link to="/settings/integrations/pos-menus" className="text-caption font-bold text-woori-deep">POS 메뉴 연결하기</Link>
          <ul className="divide-y divide-line">{data.unlinked.map((row) => <li key={row.integrationId + ':' + row.posMenuCode} className="flex flex-wrap items-center justify-between gap-2 py-2"><span className="text-label text-ink">{row.posName} <span className="text-caption text-ink-sub">{row.posMenuCode}</span></span><span className="flex items-center gap-2"><Pill tone={row.status === 'EXCLUDED' ? 'gray' : 'amber'}>{row.status === 'EXCLUDED' ? '제외' : '미연결'}</Pill><span className="num text-caption text-ink">{won(row.quantity)}개 · {won(Math.round(Number(row.revenue)))}원</span></span></li>)}</ul>
        </Card>}
      </div>}
    </Screen>
  )
}
