import { useRef, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { ArrowRight, Ticket, RefreshCw } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Sheet } from '@/components/ui/sheet'
import BenefitsTabs from '../components/BenefitsTabs'
import CouponPreview from '../components/CouponPreview'
import CouponPerformancePanel, { CouponQueryError, CouponRedemptionList } from '../components/CouponPerformancePanel'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import { useCouponReadScope, usePromotions } from '../queries'
import { useCouponPreviews } from '../useCouponPreviews'
import { benefitText, periodText, scheduleText } from '../promotionModel'
import { COUPON_PERIOD_STATUSES, COUPON_POS_STATUSES, couponPageAfterShrink } from '../couponReadModel'
import { couponExpiry, couponPreviewStatus, couponRewardText } from '../couponComposerModel'
import { todayDateKey } from '@/utils/format'
import CouponCollectionNotice from '../components/CouponCollectionNotice'

const FILTERS = [{ value: '', label: '전체' }, { value: 'RUNNING', label: '진행 중' }, { value: 'ENDED', label: '기간 종료' }, { value: 'UPCOMING', label: '운영 예정' }]
const smallAction = 'inline-flex min-h-11 cursor-pointer items-center justify-center gap-1 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-40'

function initialRange() {
  const today = todayDateKey()
  return { from: `${today.slice(0, 7)}-01`, to: couponExpiry(today, 31), status: '', page: 0 }
}

function CouponTile({ title, discount, dates, status, preview, selected, onClick }) {
  return <button type="button" onClick={onClick} className={`flex min-h-44 min-w-0 cursor-pointer flex-col gap-3 rounded-card bg-surface-muted p-5 text-left transition hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue ${selected ? 'ring-2 ring-woori-blue' : ''}`}>
    <div className="flex w-full items-center justify-between gap-2"><Ticket size={22} className="text-woori-blue" aria-hidden="true" /><span className={`rounded-chip px-2 py-1 text-[11px] font-semibold ${status === 'RUNNING' ? 'bg-woori-tint text-woori-deep' : 'bg-white text-ink-sub'}`}>{COUPON_PERIOD_STATUSES[status] ?? '상태 확인 필요'}</span></div>
    <h3 className="line-clamp-2 break-words text-label leading-relaxed font-bold text-ink">{title}</h3>
    <p className="text-caption font-semibold text-woori-deep">{discount}</p>
    <div className="mt-auto flex w-full items-end justify-between gap-2"><p className="text-[11px] leading-relaxed text-ink-sub">{dates}{preview && <span className="mt-1 block font-bold text-warning">화면 시연</span>}</p><ArrowRight size={17} className="shrink-0 text-ink-sub" aria-hidden="true" /></div>
  </button>
}

function PreviewDetails({ record }) {
  return <div className="space-y-4"><p className="rounded-input bg-woori-tint p-3 text-caption text-ink-sub">화면 시연으로 만든 쿠폰이에요. 실제 고객 발송·POS 등록·사용 실적은 없어요. 이 로그인 세션에서만 확인할 수 있어요.</p><CouponPreview draft={record.draft} storeName={record.storeName} menuNames={record.menuNames} validTo={record.validTo} /><dl className="space-y-2 text-caption text-ink-sub"><div><dt className="font-bold text-ink">발송 대상</dt><dd>{record.send.audience === 'ALL' ? '전체 고객' : record.send.audienceNote}</dd></div><div><dt className="font-bold text-ink">발송 설정</dt><dd>{record.send.schedule === 'LATER' ? `${record.send.sendAt.replace('T', ' ')} · 한국 시간` : '지금 보내기'}</dd></div></dl></div>
}

function CouponManagement() {
  const { state } = useLocation()
  const { records } = useCouponPreviews()
  const [params, setParams] = useState(() => {
    const created = records.find((record) => record.id === state?.createdPreviewId)
    return created ? { from: created.validFrom, to: created.validTo, status: '', page: 0 } : initialRange()
  })
  const [selected, setSelected] = useState(null)
  const [detail, setDetail] = useState(null)
  const now = new Date()
  const trigger = useRef(null)
  const query = usePromotions(params)
  const items = query.data?.coupons.content ?? []
  const previews = records.filter((record) => (!params.status || couponPreviewStatus(record, now) === params.status) && record.validFrom <= params.to && record.validTo >= params.from)
  const options = [...previews.map((record) => ({ key: `preview:${record.id}`, title: `${record.draft.title} (화면 시연)`, record })), ...items.map((item) => ({ key: `server:${item.coupon.couponId}`, title: item.coupon.name, item }))]
  const current = options.find((option) => option.key === selected) ?? options[0]
  const shrunk = query.isSuccess && !query.isFetching ? couponPageAfterShrink(params.page, query.data.coupons.totalPages) : null
  if (shrunk !== null) setParams({ ...params, page: shrunk })
  const change = (next) => { setParams({ ...params, ...next, page: 0 }); setSelected(null); setDetail(null) }
  const show = (event, key) => { trigger.current = event.currentTarget; setSelected(key); setDetail(key) }
  const close = () => { setDetail(null); requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true })) }
  const opened = options.find((option) => option.key === detail)
  return <>
    <div className="flex flex-wrap items-baseline gap-x-4 gap-y-1"><h2 className="text-h1 font-bold text-ink">쿠폰 관리</h2><p className="text-caption text-ink-sub">등록한 쿠폰과 사용 성과를 한눈에 확인해요.</p></div>
    <div className="flex items-center justify-between gap-3 rounded-card bg-woori-tint p-5 sm:p-6"><p className="text-label font-bold text-ink">진행 중인 쿠폰부터 지난 쿠폰까지 모아봤어요.</p><Link to="/benefits/create" className={`${smallAction} shrink-0 bg-white px-3 shadow-sm`}>쿠폰 만들기<ArrowRight size={15} aria-hidden="true" /></Link></div>
    <section aria-label="쿠폰 리스트" className="space-y-4 rounded-card border border-line p-4 sm:p-6">
      <div className="flex items-center justify-between gap-3"><h3 className="text-h2 font-bold text-ink">쿠폰 리스트</h3><button type="button" aria-label="쿠폰 목록 새로고침" disabled={query.isFetching} onClick={() => query.refetch()} className={smallAction}><RefreshCw size={18} aria-hidden="true" className={query.isFetching ? 'animate-spin' : ''} /></button></div>
      <div role="group" aria-label="쿠폰 상태" className="flex flex-wrap gap-1">{FILTERS.map((item) => <button type="button" key={item.value} aria-pressed={params.status === item.value} onClick={() => change({ status: item.value })} className={`min-h-11 cursor-pointer rounded-chip px-4 text-caption transition-colors focus-visible:outline-2 focus-visible:outline-woori-blue sm:text-label ${params.status === item.value ? 'bg-surface-muted font-bold text-ink' : 'text-ink-sub hover:bg-surface-muted'}`}>{item.label}</button>)}</div>
      <details className="text-caption text-ink-sub"><summary className="min-h-9 cursor-pointer">조회 기간 · {params.from} ~ {params.to}</summary><div className="pt-2"><SalesDateRange range={params} onChange={change} usageNote="운영 기간이 선택한 기간과 겹치는 쿠폰을 조회해요." /></div></details>
      <CouponQueryError query={query} label="쿠폰 목록" />
      {!query.data && !query.isError && <p role="status" className="rounded-input bg-surface-muted p-5 text-caption text-ink-sub">쿠폰을 불러오고 있어요.</p>}
      <div className="grid min-w-0 gap-3 sm:grid-cols-2 xl:grid-cols-3">
        {previews.map((record) => <CouponTile key={record.id} title={record.draft.title} discount={couponRewardText(record.draft, record.menuNames)} dates={`${record.validFrom} ~ ${record.validTo}`} status={couponPreviewStatus(record, now)} preview selected={current?.key === `preview:${record.id}`} onClick={(event) => show(event, `preview:${record.id}`)} />)}
        {items.map((item) => <CouponTile key={item.coupon.couponId} title={item.coupon.name} discount={item.conditionsReadable ? benefitText(item.conditions) : '쿠폰 조건 확인 필요'} dates={`${item.coupon.validFrom} ~ ${item.coupon.validTo}`} status={item.periodStatus} selected={current?.key === `server:${item.coupon.couponId}`} onClick={(event) => show(event, `server:${item.coupon.couponId}`)} />)}
      </div>
      {!options.length && query.data && <p className="rounded-input bg-surface-muted p-6 text-center text-caption text-ink-sub">이 기간·상태에 등록된 쿠폰이 없어요.</p>}
      {query.data && query.data.coupons.totalPages > 1 && <div className="flex items-center justify-between gap-2 text-caption"><button type="button" disabled={params.page === 0 || query.isFetching} onClick={() => setParams({ ...params, page: params.page - 1 })} className={smallAction}>이전</button><span>{params.page + 1} / {query.data.coupons.totalPages}</span><button type="button" disabled={query.data.coupons.last || query.isFetching} onClick={() => setParams({ ...params, page: params.page + 1 })} className={smallAction}>다음</button></div>}
    </section>
    <section aria-label="쿠폰 성과" className="space-y-4 rounded-card border border-line p-4 sm:p-6">
      <div className="flex flex-wrap items-center justify-between gap-3"><h3 className="text-h2 font-bold text-ink">쿠폰 성과</h3>{options.length > 0 && <select aria-label="성과를 확인할 쿠폰" value={current?.key ?? ''} onChange={(event) => setSelected(event.target.value)} className="min-h-11 max-w-full rounded-input border border-line bg-white px-3 text-caption text-ink">{options.map((option) => <option key={option.key} value={option.key}>{option.title}</option>)}</select>}</div>
      {current?.item ? <CouponPerformancePanel key={`${current.key}:${params.from}:${params.to}`} couponId={current.item.coupon.couponId} range={params} /> : <p className="rounded-input bg-surface-muted p-6 text-caption leading-relaxed text-ink-sub">{current?.record ? '화면 시연 쿠폰에는 실제 사용 실적이 없어요. 등록된 실제 쿠폰을 선택하면 사용 건수와 운영 전후 매출·주문 변화를 볼 수 있어요.' : '등록된 쿠폰을 선택하면 사용 건수와 운영 전후 변화를 볼 수 있어요.'}</p>}
    </section>
    <Sheet open={Boolean(opened)} onOpenChange={(open) => { if (!open) close() }} title={opened?.record?.draft.title ?? opened?.item?.coupon.name ?? '쿠폰 상세'} description={opened?.record ? '직접 만든 쿠폰 · 화면 시연' : '쿠폰 조건과 사용 내역을 확인해요.'}>
      {opened?.record && <PreviewDetails record={opened.record} />}
      {opened?.item && <div className="space-y-4"><dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-3 rounded-card bg-surface-muted p-4 text-caption"><dt className="text-ink-sub">할인 내용</dt><dd className="font-bold text-ink">{benefitText(opened.item.conditions)}</dd><dt className="text-ink-sub">기간</dt><dd>{periodText(opened.item.conditions)}</dd><dt className="text-ink-sub">이용 시간</dt><dd>{scheduleText(opened.item.conditions)}</dd><dt className="text-ink-sub">POS 등록</dt><dd>{COUPON_POS_STATUSES[opened.item.coupon.posSyncStatus] ?? '확인 필요'}</dd></dl><Link to={`/promotions/coupons/${opened.item.coupon.couponId}`} className={smallAction}>POS 반영 결과<ArrowRight size={15} /></Link><CouponCollectionNotice collection={query.data?.collections?.find((collection) => collection.integrationId === opened.item.integrationId)} /><CouponRedemptionList key={`${opened.key}:${params.from}:${params.to}`} couponId={opened.item.coupon.couponId} range={params} /></div>}
    </Sheet>
  </>
}

export default function PromotionPerformancePage() {
  const scope = useCouponReadScope()
  return <Screen title="쿠폰" back={false} tab wide>
    <BenefitsTabs />
    {scope.memberId && scope.storeId ? <CouponManagement key={`${scope.memberId}:${scope.sessionEpoch}:${scope.storeId}`} /> : <p className="rounded-card bg-surface-muted p-5 text-label text-ink-sub">로그인하고 매장을 선택해 주세요.</p>}
  </Screen>
}
