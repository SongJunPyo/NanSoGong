import { useState } from 'react'
import { Screen } from '@/components/common/layout'
import { Card } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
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
  const query = useMenuAnalysis(range, group)
  const data = query.data
  const selectPeriod = (value) => {
    setPeriod(value); setPeriodError('')
    if (value !== 'custom') { const next = recentRange(Number(value)); setRange(next); setDraft(next) }
  }
  const applyRange = () => {
    if (!draft.from || !draft.to || draft.from > draft.to || daysBetween(draft.from, draft.to) > 366) { setPeriodError('시작일과 종료일을 1~366일 범위로 선택해 주세요.'); return }
    setRange({ ...draft }); setPeriodError('')
  }
  const rows = data?.menus ?? []

  return (
    <Screen title="메뉴" back={false} tab wide compact>
      <MenuTabs />
      <MenuImproveSection />
      <h2 className="text-h1 font-bold text-ink">메뉴 판매</h2>
      <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
        <div className="flex flex-wrap items-end justify-between gap-3"><div className="w-full max-w-xs"><MenuViewControl label="메뉴 분석 분류" value={group} onChange={(value) => { setGroup(value) }} items={GROUPS} /></div><div className="w-full sm:w-48"><MenuSelect label="분석 기간" value={period} onChange={(event) => selectPeriod(event.target.value)}><option value="7">최근 7일</option><option value="14">최근 14일</option><option value="28">최근 28일</option><option value="custom">기간 직접 지정</option></MenuSelect></div></div>
        {period === 'custom' && <div className="flex flex-wrap items-end gap-3"><MenuTextField label="분석 시작일" type="date" value={draft.from} onChange={(event) => setDraft({ ...draft, from: event.target.value })} /><MenuTextField label="분석 종료일" type="date" value={draft.to} onChange={(event) => setDraft({ ...draft, to: event.target.value })} /><button type="button" onClick={applyRange} className="h-11 rounded-input bg-woori-deep px-4 text-label font-bold text-white">기간 적용</button></div>}
        {periodError && <p role="alert" className="text-caption text-danger">{periodError}</p>}
        <p className="text-caption text-ink-sub">분석 {dot(range.from)}–{dot(range.to)}{data ? ' · 비교 ' + dot(data.previousFrom) + '–' + dot(data.previousTo) : ''} · 어제까지의 판매 기준</p>
        {group !== 'ALL' && <p className="text-caption text-ink-sub">상위 분류는 메뉴 관리에서 등록한 카테고리로 나눠요. 분류를 등록하지 않은 카테고리의 메뉴와 POS 미연결 판매는 전체에서만 보여요.</p>}
      </Card>
      {query.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{query.error.message}</p><button type="button" onClick={() => query.refetch()} className="min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-woori-deep">다시 불러오기</button></Card> : query.isPending ? <SkeletonCard lines={7} /> : <div aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-4">
        {(!data.received || !data.previousReceived) && <Card tone="amber" gap="gap-1" pad="p-4"><p className="text-label font-bold text-ink">{!data.received ? '분석 기간의 판매 자료를 다 받지 못했어요' : '비교 기간의 판매 자료를 다 받지 못했어요'}</p><p className="text-caption text-ink-sub">받지 못한 날은 판매 0이 아니라 확인 불가예요. 증감률과 인기 · 부진 판단은 두 기간을 모두 받았을 때만 계산해요.{data.receivedFrom ? ` 판매 자료는 ${data.receivedFrom}부터 있어요.` : ''}</p></Card>}
        <dl className="grid grid-cols-2 gap-3">
          {[['선택 분류 매출', amount(data.totalRevenue, '원')], ['판매 수량', amount(data.totalQuantity, '개')]].map(([label, value]) => <div key={label} className="min-w-0 rounded-card bg-surface-muted p-4"><dt className="text-caption text-ink-sub">{label}</dt><dd className="num mt-2 break-words text-[20px] font-bold text-ink">{value}</dd></div>)}
        </dl>
        <MenuSalesTable key={`${group}:${range.from}:${range.to}`} rows={rows} />

      </div>}
    </Screen>
  )
}
