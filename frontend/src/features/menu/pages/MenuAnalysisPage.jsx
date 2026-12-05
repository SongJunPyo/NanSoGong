import { useState } from 'react'
import { Link } from 'react-router-dom'
import { RefreshCw, TrendingDown, TrendingUp, Trophy } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, H2, Pill } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { useMenuAnalysis } from '@/features/menu/queries'
import { EXCLUDED_REASON_LABEL, GROUPS, changeText, daysBetween, recentRange } from '@/features/menu/menuModel'
import { won } from '@/lib/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import MenuTabs from '@/features/menu/components/MenuTabs'
import MenuViewControl from '@/features/menu/components/MenuViewControl'
import MenuImproveSection from '@/features/menu/components/MenuImproveSection'
import { MenuSelect, MenuTextField } from '@/features/menu/components/MenuFields'

const dot = (date) => date ? date.slice(5).replace('-', '.') : '—'
const amount = (value, unit) => value == null ? '확인 불가' : won(Math.round(Number(value))) + unit

function Change({ value }) {
  return <span className={'num text-caption font-bold ' + (value == null ? 'text-ink-mute' : value >= 0 ? 'text-woori-deep' : 'text-danger')}>{changeText(value)}</span>
}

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
  const [expanded, setExpanded] = useState(false)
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
    setPeriod(value); setExpanded(false); setPeriodError('')
    if (value !== 'custom') { const next = recentRange(Number(value)); setRange(next); setDraft(next) }
  }
  const applyRange = () => {
    if (!draft.from || !draft.to || draft.from > draft.to || daysBetween(draft.from, draft.to) > 366) { setPeriodError('시작일과 종료일을 1~366일 범위로 선택해 주세요.'); return }
    setRange({ ...draft }); setPeriodError(''); setExpanded(false)
  }
  const rows = data?.menus ?? []
  const maxQuantity = Math.max(...rows.map((row) => row.quantity ?? 0), 1)
  const first = rows.find((row) => row.rank === 1 && row.quantity > 0)

  return (
    <Screen title="메뉴" back={false} tab wide compact>
      <MenuTabs />
      <div className="rounded-card border border-woori-blue/20 bg-woori-tint p-4 sm:p-5"><MenuImproveSection /></div>
      <div className="flex flex-wrap items-start justify-between gap-3"><div><h2 className="text-h2 font-bold text-ink">메뉴 분석</h2><p className="mt-1 text-label text-ink-sub">잘 팔리는 메뉴와 개선이 필요한 메뉴를 비교해요.</p></div><button type="button" disabled={refreshing} aria-busy={refreshing} onClick={refresh} className="inline-flex min-h-11 items-center gap-2 rounded-input border border-line px-3 text-label font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue disabled:opacity-70"><RefreshCw size={15} aria-hidden="true" className={refreshing ? 'animate-spin' : ''} />{refreshing ? '새로고침 중…' : '새로고침'}</button></div>
      <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
        <div className="flex flex-wrap items-end justify-between gap-3"><div className="w-full max-w-xs"><MenuViewControl label="메뉴 분석 분류" value={group} onChange={(value) => { setGroup(value); setExpanded(false) }} items={GROUPS} /></div><div className="w-full sm:w-48"><MenuSelect label="분석 기간" value={period} onChange={(event) => selectPeriod(event.target.value)}><option value="7">최근 7일</option><option value="14">최근 14일</option><option value="28">최근 28일</option><option value="custom">기간 직접 지정</option></MenuSelect></div></div>
        {period === 'custom' && <div className="flex flex-wrap items-end gap-3"><MenuTextField label="분석 시작일" type="date" value={draft.from} onChange={(event) => setDraft({ ...draft, from: event.target.value })} /><MenuTextField label="분석 종료일" type="date" value={draft.to} onChange={(event) => setDraft({ ...draft, to: event.target.value })} /><button type="button" onClick={applyRange} className="h-11 rounded-input bg-woori-deep px-4 text-label font-bold text-white">기간 적용</button></div>}
        {periodError && <p role="alert" className="text-caption text-danger">{periodError}</p>}
        <p className="text-caption text-ink-sub">분석 {dot(range.from)}–{dot(range.to)}{data ? ' · 비교 ' + dot(data.previousFrom) + '–' + dot(data.previousTo) : ''} · 어제까지의 판매 기준</p>
        {group !== 'ALL' && <p className="text-caption text-ink-sub">상위 분류는 메뉴 관리에서 등록한 카테고리로 나눠요. 분류를 등록하지 않은 카테고리의 메뉴와 POS 미연결 판매는 전체에서만 보여요.</p>}
      </Card>
      {query.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{query.error.message}</p><button type="button" onClick={() => query.refetch()} className="min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-woori-deep">다시 불러오기</button></Card> : query.isPending ? <SkeletonCard lines={7} /> : <div aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-4">
        {(!data.received || !data.previousReceived) && <Card tone="amber" gap="gap-1" pad="p-4"><p className="text-label font-bold text-ink">{!data.received ? '분석 기간의 판매 자료를 다 받지 못했어요' : '비교 기간의 판매 자료를 다 받지 못했어요'}</p><p className="text-caption text-ink-sub">받지 못한 날은 판매 0이 아니라 확인 불가예요. 증감률과 인기 · 부진 판단은 두 기간을 모두 받았을 때만 계산해요.{data.receivedFrom ? ` 판매 자료는 ${data.receivedFrom}부터 있어요.` : ''}</p></Card>}
        <dl className="grid grid-cols-2 gap-3 sm:grid-cols-3">
          {[['선택 분류 매출', amount(data.totalRevenue, '원')], ['판매 수량', amount(data.totalQuantity, '개')], ['판매 1위', first?.name ?? '자료 없음']].map(([label, value], index) => <div key={label} className={`min-w-0 rounded-card p-4 ${index === 2 ? 'col-span-2 sm:col-span-1' : ''} ${index === 0 ? 'bg-hero text-white' : 'border border-line bg-white'}`}><dt className={`text-caption ${index === 0 ? 'text-[#d9ebfa]' : 'text-ink-sub'}`}>{label}</dt><dd className={`num mt-2 text-[18px] font-bold sm:text-xl ${index === 0 ? 'text-white' : 'text-ink'}`}>{value}</dd></div>)}
        </dl>
        <Card tone="line" gap="gap-4" pad="p-4 sm:p-6">
          <div className="flex flex-wrap items-center justify-between gap-2"><H2><span className="flex items-center gap-2"><Trophy size={19} className="text-woori-blue" aria-hidden="true" />판매 TOP 10</span></H2><Pill tone="gray">앱 메뉴 기준</Pill></div>
          <div className="hidden grid-cols-[2rem_minmax(0,2fr)_1fr_1.2fr_1fr] gap-3 border-b border-line pb-2 text-caption text-ink-sub md:grid"><span>순위</span><span>메뉴명 · 카테고리</span><span className="text-right">판매 수량</span><span className="text-right">매출액</span><span className="text-right">이전 기간 대비</span></div>
          <ol className="divide-y divide-line">{rows.slice(0, expanded ? undefined : 10).map((row) => <li key={row.menuId} className="grid grid-cols-[2rem_minmax(0,1fr)_auto] items-center gap-x-3 gap-y-2 py-3 md:grid-cols-[2rem_minmax(0,2fr)_1fr_1.2fr_1fr]">
            <span className={'flex size-7 items-center justify-center rounded-lg text-caption font-bold ' + (row.rank === 1 ? 'bg-woori-deep text-white' : 'bg-surface-muted text-ink-sub')}>{row.rank ?? '—'}</span>
            <div className="min-w-0"><p className="text-label font-bold text-ink">{row.name}</p><p className="mt-1 text-caption text-ink-sub">{row.category ?? '미분류'}{row.excludedReason ? ' · ' + (EXCLUDED_REASON_LABEL[row.excludedReason] ?? row.excludedReason) : ''}</p>{row.quantity != null && <div aria-hidden="true" className="mt-2 h-1.5 overflow-hidden rounded-full bg-surface-muted"><div className="h-full rounded-full bg-woori-blue" style={{ width: `${row.quantity / maxQuantity * 100}%` }} /></div>}</div>
            <strong className="num text-right text-label text-woori-deep">{amount(row.quantity, '개')}</strong>
            <p className="num col-start-2 text-caption text-ink-sub md:col-start-auto md:text-right md:text-label md:text-ink">{amount(row.revenue, '원')}{row.revenueShare != null && <span className="ml-1 text-caption text-ink-sub">({Number(row.revenueShare).toFixed(1)}%)</span>}</p><div className="text-right"><Change value={row.changeRate} /></div>
          </li>)}</ol>
          {rows.length > 10 && <button type="button" aria-expanded={expanded} onClick={() => setExpanded(!expanded)} className="min-h-11 rounded-input bg-surface-muted text-label font-bold text-woori-deep">{expanded ? 'TOP 10만 보기' : '더보기 · 전체 ' + rows.length + '개 메뉴 확인'}</button>}
          {!rows.length && <p role="status" className="py-4 text-center text-label text-ink-sub">분석할 메뉴가 없어요. 메뉴를 등록하고 POS 메뉴와 연결해 주세요.</p>}
        </Card>
        <div className="grid items-start gap-4 lg:grid-cols-2">
          <Card gap="gap-4" pad="p-4 sm:p-5"><H2><span className="flex items-center gap-2"><TrendingUp size={18} className="text-woori-blue" aria-hidden="true" />인기 메뉴</span></H2>{data.popular.map((row) => <div key={row.menuId} className="rounded-input bg-white p-3"><div className="flex flex-wrap items-center justify-between gap-2"><strong className="text-label text-ink">{row.name}</strong><Change value={row.changeRate} /></div><p className="mt-2 text-caption text-ink-sub">판매 {won(row.quantity)}개 · 매출 비중 {row.revenueShare == null ? '확인 불가' : Number(row.revenueShare).toFixed(1) + '%'} · 판매량 {row.rank}위</p></div>)}{!data.popular.length && <p className="text-caption text-ink-sub">비교 가능한 판매 자료가 부족해요.</p>}</Card>
          <Card tone="amber" gap="gap-4" pad="p-4 sm:p-5"><H2><span className="flex items-center gap-2"><TrendingDown size={18} className="text-warning" aria-hidden="true" />부진·개선 검토 메뉴</span></H2>{data.poor.map((row) => <div key={row.menuId} className="rounded-input bg-white p-3"><div className="flex flex-wrap items-center justify-between gap-2"><strong className="text-label text-ink">{row.name}</strong><Change value={row.changeRate} /></div><p className="mt-2 text-caption text-ink-sub">판매 {won(row.quantity)}개 · 비교 기간 {won(row.previousQuantity)}개</p></div>)}{!data.poor.length && <p className="text-caption text-ink-sub">판매 감소를 판단할 충분한 자료가 없거나 현재 감소 메뉴가 없어요.</p>}<p className="text-caption text-ink-sub">삭제 · 판매 중지 · 시즌 외 메뉴, 비교 기간 판매가 없는 메뉴와 판매 자료를 다 받지 못한 기간은 부진 판단에서 빼요.</p></Card>
        </div>
        {data.unlinked.length > 0 && <Card tone="line" gap="gap-3" pad="p-4 sm:p-5">
          <H2>앱 메뉴에 연결되지 않은 POS 판매</H2>
          <p className="text-caption text-ink-sub">아래 판매는 순위 · 합계 · 인기 · 부진에 들어가지 않아요. POS 메뉴를 앱 메뉴에 연결하면 지난 판매도 그 메뉴로 세요. <Link to="/settings/integrations/pos-menus" className="font-bold text-woori-deep underline">POS 메뉴 연결하기</Link></p>
          <ul className="divide-y divide-line">{data.unlinked.map((row) => <li key={row.integrationId + ':' + row.posMenuCode} className="flex flex-wrap items-center justify-between gap-2 py-2"><span className="text-label text-ink">{row.posName} <span className="text-caption text-ink-sub">{row.posMenuCode}</span></span><span className="flex items-center gap-2"><Pill tone={row.status === 'EXCLUDED' ? 'gray' : 'amber'}>{row.status === 'EXCLUDED' ? '제외' : '미연결'}</Pill><span className="num text-caption text-ink">{won(row.quantity)}개 · {won(Math.round(Number(row.revenue)))}원</span></span></li>)}</ul>
        </Card>}
      </div>}
    </Screen>
  )
}
