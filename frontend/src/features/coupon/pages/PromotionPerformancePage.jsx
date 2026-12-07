import { useRef, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { ArrowRight, LoaderCircle } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Sheet } from '@/components/ui/sheet'
import BenefitsTabs from '../components/BenefitsTabs'
import CouponTicketCard, { CouponTicketPlaceholders } from '../components/CouponTicketCard'
import CouponManagementActions from '../components/CouponManagementActions'
import CouponPerformancePanel, { CouponQueryError, CouponUsageStats } from '../components/CouponPerformancePanel'
import SalesOverviewDateRange from '@/features/sales/components/SalesOverviewDateRange'
import { useCouponReadScope, usePromotions } from '../queries'
import { useCouponPreviews } from '../useCouponPreviews'
import { benefitText } from '../promotionModel'
import { COUPON_PERIOD_STATUSES, couponPageAfterShrink } from '../couponReadModel'
import { couponExpiry, couponPreviewStatus, couponRewardText } from '../couponComposerModel'
import { todayDateKey } from '@/utils/format'

const FILTERS = [{ value: '', label: '전체' }, { value: 'RUNNING', label: '진행 중' }, { value: 'ENDED', label: '기간 종료' }, { value: 'UPCOMING', label: '운영 예정' }]
const smallAction = 'inline-flex min-h-11 cursor-pointer items-center justify-center gap-1 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-40'

function initialRange() {
  const today = todayDateKey()
  return { from: `${today.slice(0, 7)}-01`, to: couponExpiry(today, 31), status: '', page: 0 }
}

function CouponTile({ title, discount, dates, status, preview, selected, onClick, readOnly }) {
  return <CouponTicketCard title={title} discount={discount} dates={dates} status={status === 'CANCELLED' ? '취소됨' : COUPON_PERIOD_STATUSES[status] ?? '상태 확인 필요'} preview={preview} selected={selected} onClick={onClick} readOnly={readOnly} />
}


function CouponManagement() {
  const { state } = useLocation()
  const { records } = useCouponPreviews()
  const [params, setParams] = useState(() => {
    const created = records.find((record) => record.id === state?.createdPreviewId)
    if (state?.updatedCoupon) return { from: state.updatedCoupon.validFrom, to: state.updatedCoupon.validTo, status: '', page: 0 }
    return created ? { from: created.validFrom, to: created.validTo, status: '', page: 0 } : initialRange()
  })
  const [selected, setSelected] = useState(() => state?.updatedCoupon ? `server:${state.updatedCoupon.couponId}` : null)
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
    <section aria-label="쿠폰 사용 현황" className="space-y-4">
      <div className="flex items-center justify-between gap-3"><h2 className="text-h1 font-bold text-ink">쿠폰 사용 현황</h2>{query.isFetching && <LoaderCircle size={18} aria-label="쿠폰 조회 중" role="status" className="animate-spin text-woori-blue" />}</div>
      <div className="flex min-w-0 items-center justify-between gap-1">
        <div role="group" aria-label="쿠폰 상태" className="flex shrink-0">{FILTERS.map((item) => <button type="button" key={item.value} aria-pressed={params.status === item.value} onClick={() => change({ status: item.value })} className={`min-h-8 cursor-pointer border-b-2 px-1 text-[12px] font-bold whitespace-nowrap transition-colors hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue ${params.status === item.value ? 'border-ink text-ink' : 'border-transparent text-ink-sub'}`}>{item.label}</button>)}</div>
        <SalesOverviewDateRange range={params} today={todayDateKey()} maxDate="2100-12-31" compact standalone onChange={change} />
      </div>
      <CouponQueryError query={query} label="쿠폰 목록" />
      {!query.data && !query.isError && <p role="status" className="rounded-input bg-surface-muted p-5 text-caption text-ink-sub">쿠폰을 불러오고 있어요.</p>}
      <div className="grid min-w-0 grid-cols-2 items-stretch gap-3 sm:grid-cols-3 lg:grid-cols-4">
        {previews.map((record) => <CouponTile key={record.id} title={record.draft.title} discount={couponRewardText(record.draft, record.menuNames)} dates={`${record.validFrom} ~ ${record.validTo}`} status={couponPreviewStatus(record, now)} preview selected={current?.key === `preview:${record.id}`} onClick={(event) => show(event, `preview:${record.id}`)} />)}
        {items.map((item) => <CouponTile key={item.coupon.couponId} title={item.coupon.name} discount={item.conditionsReadable ? benefitText(item.conditions) : '쿠폰 조건 확인 필요'} dates={`${item.coupon.validFrom} ~ ${item.coupon.validTo}`} status={item.periodStatus} selected={current?.key === `server:${item.coupon.couponId}`} onClick={(event) => show(event, `server:${item.coupon.couponId}`)} />)}
        <CouponTicketPlaceholders count={options.length} />
      </div>
      {!options.length && query.data && <p className="rounded-input bg-surface-muted p-6 text-center text-caption text-ink-sub">이 기간·상태에 등록된 쿠폰이 없어요.</p>}
      {query.data && query.data.coupons.totalPages > 1 && <div className="flex items-center justify-between gap-2 text-caption"><button type="button" disabled={params.page === 0 || query.isFetching} onClick={() => setParams({ ...params, page: params.page - 1 })} className={smallAction}>이전</button><span>{params.page + 1} / {query.data.coupons.totalPages}</span><button type="button" disabled={query.data.coupons.last || query.isFetching} onClick={() => setParams({ ...params, page: params.page + 1 })} className={smallAction}>다음</button></div>}
    </section>
    <Sheet open={Boolean(opened)} onOpenChange={(open) => { if (!open) close() }} title="쿠폰 사용 현황" description={opened?.record ? '직접 만든 쿠폰 · 화면 시연' : '선택한 쿠폰의 사용 실적과 운영 전후 변화를 확인해요.'}>
      {opened?.record && <div className="space-y-4">
        <CouponTile readOnly selected title={opened.record.draft.title} discount={couponRewardText(opened.record.draft, opened.record.menuNames)} dates={`${opened.record.validFrom} ~ ${opened.record.validTo}`} status={couponPreviewStatus(opened.record, now)} preview />
        <CouponUsageStats />
        <p className="rounded-input bg-surface-muted p-4 text-caption text-ink-sub">화면 시연 쿠폰에는 실제 사용 실적과 운영 전후 비교 자료가 없어요.</p>
        <CouponManagementActions key={opened.key} record={opened.record} />
      </div>}
      {opened?.item && <div className="space-y-4">
        <CouponTile readOnly selected title={opened.item.coupon.name} discount={opened.item.conditionsReadable ? benefitText(opened.item.conditions) : '쿠폰 조건 확인 필요'} dates={`${opened.item.coupon.validFrom} ~ ${opened.item.coupon.validTo}`} status={opened.item.periodStatus} />
        <CouponPerformancePanel key={`${opened.key}:${params.from}:${params.to}`} couponId={opened.item.coupon.couponId} range={params} initialUsage={opened.item.usage} />
        <CouponManagementActions key={opened.key} item={opened.item} onCancelled={close} />
        <Link to={`/promotions/coupons/${opened.item.coupon.couponId}`} className={smallAction}>POS 반영 결과<ArrowRight size={15} /></Link>
      </div>}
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
