import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import { CalendarDays, ChevronDown, Ticket } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, H2, Pill } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { SkeletonCard } from '@/components/ui/loading'
import BenefitsTabs from '@/features/coupon/components/BenefitsTabs'
import SalesViewControl from '@/features/sales/components/SalesViewControl'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import { formatSalesDate, salesDateRangeLabel } from '@/features/sales/analytics'
import { cashflowDefaultRange } from '@/utils/cashflow'
import { formatCashflowAmount, formatCashflowSyncedAt } from '@/utils/format'
import { useCouponReadScope, usePromotions, usePromotionPerformance, usePromotionRedemptions } from '@/features/coupon/queries'
import { couponReadScopeKey } from '@/features/coupon/coupon-read-queries'
import { COUPON_PERIOD_STATUSES, COUPON_POS_STATUSES, COUPON_USAGE_STATUSES, COUPON_EVENT_TYPES, couponReasonMessages, couponUsageMetrics, couponComparisonMetrics, couponPageAfterShrink } from '@/features/coupon/couponReadModel'

const actionClass = 'min-h-11 rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-40'
const rangeText = (from, to) => `${formatSalesDate(from, true)} – ${formatSalesDate(to, true)}`

function QueryError({ query, label }) {
  return query.isError && <div className="flex flex-col items-start gap-2"><InlineError>{label}: {query.error.message}{query.data && ' · 이전 조회 결과를 표시하고 있어요.'}</InlineError><button type="button" className={actionClass} disabled={query.isFetching} onClick={() => query.refetch()}>{query.isFetching ? '조회 중…' : `${label} 다시 조회`}</button></div>
}

function Pages({ page, data, busy, onChange, label }) {
  return <nav aria-label={label} className="flex items-center justify-between gap-2 text-caption">
    <button type="button" className={actionClass} disabled={page === 0 || busy} onClick={() => onChange(page - 1)}>이전</button>
    <span>{data.totalPages ? `${page + 1} / ${data.totalPages}` : '0 / 0'}</span>
    <button type="button" className={actionClass} disabled={data.last || busy} onClick={() => onChange(page + 1)}>다음</button>
  </nav>
}

function UsageCard({ item, range, open, onToggle }) {
  const { coupon, usage, periodStatus } = item
  return <Card tone="line" pad="p-4 sm:p-5" gap="gap-4" className={open ? 'border-woori-deep' : undefined}>
    <div className="flex flex-wrap items-start justify-between gap-2"><h3 className="min-w-0 text-body font-bold text-ink">{coupon.name}</h3><Pill tone={periodStatus === 'RUNNING' ? 'deep' : 'gray'}>{COUPON_PERIOD_STATUSES[periodStatus] ?? '기간 상태 확인 필요'}</Pill></div>
    <dl className="flex flex-col gap-2 text-caption">
      <div className="flex flex-wrap justify-between gap-2"><dt className="flex items-center gap-1 text-ink-sub"><CalendarDays size={13} aria-hidden="true" />운영 기간</dt><dd>{rangeText(coupon.validFrom, coupon.validTo)}</dd></div>
      <div className="flex flex-wrap justify-between gap-2"><dt className="text-ink-sub">POS 등록</dt><dd className="flex items-center gap-2">{COUPON_POS_STATUSES[coupon.posSyncStatus] ?? '확인 필요'}<Link to={`/promotions/coupons/${coupon.couponId}`} className="font-bold text-woori-deep underline">결과 보기</Link></dd></div>
    </dl>
    <Pill tone="gray">{COUPON_USAGE_STATUSES[usage.status] ?? '사용 현황 확인 필요'}</Pill>
    <dl className="grid grid-cols-2 gap-x-4 gap-y-5 rounded-input bg-woori-tint p-4">
      {couponUsageMetrics(usage).map(([label, value]) => <div key={label} className="min-w-0"><dt className="text-caption text-ink-sub">{label}</dt><dd className="num mt-1 break-words text-xl font-bold text-woori-deep">{value}</dd></div>)}
    </dl>
    <p className="text-caption text-ink-sub">수신 기록 한정 · {usage.realPosVerified ? '실제 POS 수집 검증됨' : '실제 POS 수집 검증 전'} · {usage.provenance === 'UNVERIFIED' ? '실제/데모 출처 미확인' : '출처 확인 필요'}</p>
    <ul className="list-inside list-disc text-caption leading-relaxed text-ink-sub">{couponReasonMessages(usage.missingReasons).map((message) => <li key={message}>{message}</li>)}</ul>
    <p className="text-caption text-ink-sub">마지막 기록 수신 · {formatCashflowSyncedAt(usage.lastReceivedAt)}<br />마지막 수신 시각이 전체 수집 완료를 뜻하지는 않아요.</p>
    <button type="button" aria-expanded={open} aria-controls={`performance-${coupon.couponId}`} onClick={onToggle} className={`inline-flex min-h-11 items-center justify-center gap-1.5 rounded-input px-3 text-label font-bold ${open ? 'bg-woori-deep text-white' : 'border border-line text-woori-deep'}`}>사용 내역·성과 {open ? '접기' : '보기'}<ChevronDown size={16} aria-hidden="true" className={open ? 'rotate-180' : ''} /></button>
    {open && <div id={`performance-${coupon.couponId}`} role="region" aria-label={`${coupon.name} 사용 내역·성과`} className="flex min-w-0 flex-col gap-5 border-t border-line pt-4"><PerformanceDetails couponId={coupon.couponId} range={range} /></div>}
  </Card>
}

function Comparison({ comparison }) {
  const metrics = couponComparisonMetrics(comparison)
  return <>
    <p role="status" className="text-label font-bold text-woori-deep">{comparison.comparable ? '매장 전체 운영 전·중 관측 비교' : '전후 증감 비교 불가'}</p>
    <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
      {[['운영 전', comparison.before], ['운영 중', comparison.during]].map(([label, window]) => <div key={label} className="rounded-input bg-surface-muted p-3 text-caption"><p className="font-bold">{label}</p>{window ? <><p>{rangeText(window.from, window.to)}</p><p>매출 수신 {window.receivedDays} / {window.calendarDays}일 · {window.complete ? '해당 기간 수신됨' : '일부 자료 미수신'}{window.inProgress && ' · 진행 중'}</p></> : <p>비교 기간 확인 불가</p>}</div>)}
    </div>
    {metrics.map((m) => <div key={m.label} className="rounded-input bg-woori-tint p-3 text-caption"><p className="mb-2 font-bold">{m.label}</p><dl className="grid grid-cols-2 gap-3"><div><dt>운영 전</dt><dd className="num font-bold">{m.before}</dd></div><div><dt>운영 중</dt><dd className="num font-bold">{m.during}</dd></div><div><dt>변화</dt><dd className="num font-bold">{m.change}</dd></div><div><dt>변화율</dt><dd className="num font-bold">{m.rate}</dd></div></dl></div>)}
    <ul className="list-inside list-disc text-caption leading-relaxed text-ink-sub">{couponReasonMessages(comparison.limitations).map((message) => <li key={message}>{message}</li>)}</ul>
  </>
}

function PerformanceDetails({ couponId, range }) {
  const performance = usePromotionPerformance(couponId, range)
  const [page, setPage] = useState(0)
  const records = usePromotionRedemptions(couponId, range, page)
  const shrunk = records.isSuccess && !records.isFetching ? couponPageAfterShrink(page, records.data.events.totalPages) : null
  if (shrunk !== null) setPage(shrunk)
  return <>
    <section aria-label="전후 비교" aria-busy={performance.isFetching} className="flex flex-col gap-3">
      <H2>전후 비교</H2><QueryError query={performance} label="성과" />
      {!performance.data && !performance.isError && <p role="status" className="text-caption">성과를 불러오고 있어요…</p>}
      {performance.data && <><Comparison comparison={performance.data.comparison} /><p className="text-caption text-ink-sub">성과 조회 · {formatCashflowSyncedAt(performance.data.asOf)}</p></>}
    </section>
    <section aria-label="사용·취소·환불 내역" aria-busy={records.isFetching} className="flex flex-col gap-3 border-t border-line pt-4">
      <H2>사용·취소·환불 내역</H2><p className="text-caption text-ink-sub">이벤트 발생일 기준 원본 기록이에요. 사용일 기준 집계와 건수가 다를 수 있어요.</p>
      <QueryError query={records} label="사용 내역" />
      {!records.data && !records.isError && <p role="status" className="text-caption">사용 내역을 불러오고 있어요…</p>}
      {records.data && <>
        <p className="text-caption text-ink-sub">수신 기록 {records.data.events.totalElements}건 · {records.data.complete ? '이 범위 수집됨' : '전체 수집 미확인'} · {records.data.source === 'STORED_POS_EVENTS' ? '저장된 POS 이벤트 · 실제/데모 출처 미확인' : '출처 확인 필요'}</p>
        {records.data.events.content.length === 0 ? <p className="text-caption text-ink-sub">이 기간에 받은 이벤트 기록이 없어요. 실제 사용이 0건이라는 뜻은 아니에요.</p>
          : <ul className="flex flex-col gap-2">{records.data.events.content.map((event) => <li key={event.redemptionId} className="rounded-input bg-surface-muted p-3 text-caption"><div className="flex flex-wrap justify-between gap-2"><strong>{COUPON_EVENT_TYPES[event.eventType] ?? '유형 확인 필요'}</strong><span>{formatCashflowSyncedAt(event.occurredAt)}</span></div><p>할인 기록 {formatCashflowAmount(event.discountAmount, true)} · 주문 기록 {formatCashflowAmount(event.orderAmount)}</p>{event.originalRedemptionId != null && <p className="text-ink-sub">원래 사용 기록 #{event.originalRedemptionId}</p>}</li>)}</ul>}
        <Pages label="사용 내역 페이지" page={page} data={records.data.events} busy={records.isFetching} onChange={setPage} />
        <p className="text-caption text-ink-sub">내역 조회 · {formatCashflowSyncedAt(records.data.asOf)}</p>
      </>}
    </section>
  </>
}

function PerformanceContent({ scope }) {
  const client = useQueryClient()
  const [params, setParams] = useState(() => ({ ...cashflowDefaultRange(), status: 'RUNNING', page: 0 }))
  const [openId, setOpenId] = useState(null)
  const [refreshing, setRefreshing] = useState(false)
  const query = usePromotions(params)
  const data = query.data
  const shrunk = query.isSuccess && !query.isFetching ? couponPageAfterShrink(params.page, data.coupons.totalPages) : null
  if (shrunk !== null) {
    setParams({ ...params, page: shrunk })
    setOpenId(null)
  }
  const change = (next) => { setParams({ ...params, ...next, page: 0 }); setOpenId(null) }
  const refresh = async () => {
    setRefreshing(true)
    try { await client.invalidateQueries({ queryKey: couponReadScopeKey(scope) }) }
    finally { setRefreshing(false) }
  }
  return <>
    <div className="flex flex-wrap items-start justify-between gap-2"><p className="text-label text-ink-sub">선택한 기간에 운영하는 혜택을 확인해요.</p><button type="button" disabled={refreshing || query.isFetching} className={actionClass} onClick={refresh}>{refreshing || query.isFetching ? '새로고침 중…' : '새로고침'}</button></div>
    <SalesDateRange range={params} onChange={change} usageNote="운영 기간이 선택한 기간과 겹치는 혜택을 조회해요. 사용 현황은 선택한 기간, 전후 비교는 서버가 정한 기간 기준이에요." />
    <SalesViewControl label="프로모션 상태" value={params.status} onChange={(status) => change({ status })} items={Object.entries(COUPON_PERIOD_STATUSES).map(([value, label]) => ({ value, label }))} />
    <p className="text-caption text-ink-sub">진행·종료 상태는 한국 오늘과 운영 기간 기준이에요. POS 등록 상태와는 달라요.</p>
    <QueryError query={query} label="혜택 목록" />
    {!data && !query.isError && <div role="status"><SkeletonCard lines={5} /><p className="text-caption">혜택 목록을 불러오고 있어요…</p></div>}
    {data && <section aria-label="혜택 목록" aria-busy={query.isFetching} className="flex min-w-0 flex-col gap-4">
      <H2><span className="flex items-center gap-2"><Ticket size={19} aria-hidden="true" className="text-woori-deep" />사용 현황 · {data.coupons.totalElements}개</span></H2>
      {data.coupons.content.length === 0 ? <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">이 기간·상태에 맞는 승인된 혜택이 없어요. 실제 사용 건수가 0건이라는 뜻은 아니에요.</p>
        : <div className="grid min-w-0 items-start gap-4 xl:grid-cols-2">{data.coupons.content.map((item) => <UsageCard key={item.coupon.couponId} item={item} range={params} open={openId === item.coupon.couponId} onToggle={() => setOpenId(openId === item.coupon.couponId ? null : item.coupon.couponId)} />)}</div>}
      <Pages label="혜택 목록 페이지" page={params.page} data={data.coupons} busy={query.isFetching} onChange={(page) => { setParams({ ...params, page }); setOpenId(null) }} />
      <p className="text-caption text-ink-sub">조회 기간 · {salesDateRangeLabel(data)}<br />목록 조회 · {formatCashflowSyncedAt(data.asOf)}</p>
    </section>}
    <p className="rounded-input bg-surface-muted p-3 text-caption text-ink-sub">운영 종료·복구는 지원 API가 없어 이 화면에서 제공하지 않아요. 조회만으로 POS 상태가 바뀌지 않아요.</p>
  </>
}

/** #213: 승인 쿠폰의 실제 조회 API만 연결한다. 추천·승인·POS 등록은 별도 흐름이다. */
export default function PromotionPerformancePage() {
  const scope = useCouponReadScope()
  return <Screen title="혜택" back={false} tab wide compact>
    <BenefitsTabs />
    <div><h2 className="text-h2 font-bold text-ink">혜택 성과</h2><p className="mt-1 text-label text-ink-sub">사용 실적과 운영 전후 변화를 함께 확인해요.</p></div>
    {!scope.memberId ? <Card><p>로그인 후 혜택을 조회할 수 있어요.</p><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
      : !scope.storeId ? <Card><p>혜택을 조회할 매장을 선택해 주세요.</p><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
        : <PerformanceContent key={`${scope.memberId}:${scope.sessionEpoch}:${scope.storeId}`} scope={scope} />}
  </Screen>
}
