import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Card, H2, Pill } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useSalesForecast } from '@/features/sales/queries'
import { forecastDefaultRange, FORECAST_STATUS, forecastReasonMessages } from '@/features/sales/forecastModel'
import { formatSalesDate } from '@/features/sales/analytics'
import { formatCashflowAmount, formatCashflowSyncedAt } from '@/utils/format'
import SalesDateRange from './SalesDateRange'
import SalesForecastChart from './SalesForecastChart'

export default function SalesForecastSection() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const epoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  if (!memberId) return <Card><p>로그인 후 예상 판매액을 조회할 수 있어요.</p><Link to="/login">로그인하기</Link></Card>
  if (!storeId) return <Card><p>예상 판매액을 조회할 매장을 선택해 주세요.</p><Link to="/">홈에서 매장 선택</Link></Card>
  return <ForecastContent key={`${memberId}:${epoch}:${storeId}`} />
}

function ForecastContent() {
  const [range, setRange] = useState(forecastDefaultRange)
  const query = useSalesForecast(range)
  const data = query.data
  return <Card tone="line" gap="gap-4" pad="p-4 sm:p-6">
    <div className="flex flex-wrap items-center justify-between gap-2"><H2>예상 매출 · 현재 판매가 기준</H2><button type="button" disabled={query.isFetching} onClick={() => query.refetch()} className="min-h-11 rounded-input border border-line px-3 text-label font-bold text-woori-deep disabled:opacity-40">{query.isFetching ? '새로고침 중…' : '예상 판매액 새로고침'}</button></div>
    <SalesDateRange range={range} onChange={setRange} usageNote="실제는 어제까지, 오늘부터는 저장된 메뉴별 예측을 현재 판매가로 환산해요. 예측이 없는 기간은 확인 불가로 남겨요." />
    {query.isError && <InlineError>{query.error.message}{data && ' · 이전 조회 결과를 표시하고 있어요.'}</InlineError>}
    {!data && !query.isError && <p role="status" className="py-8 text-center text-label text-ink-sub">예상 판매액을 불러오고 있어요…</p>}
    {data && <>
      <Pill tone={data.status === 'COMPLETE' ? 'blue' : 'gray'}>{FORECAST_STATUS[data.status] ?? '예측 상태 확인 필요'}</Pill>
      <div className="rounded-input bg-woori-tint p-4"><p className="text-caption text-ink-sub">조회 기간 전체 예상 합계</p><p className="num mt-1 break-words text-[26px] font-bold text-woori-deep">{formatCashflowAmount(data.totals.total)}</p><p className="mt-2 text-caption text-ink-sub">{data.coverage.actualDays ? `실제 매출 ${formatCashflowAmount(data.totals.actualAmount)}` : '실제 집계 구간 없음'} + {data.coverage.forecastDays ? `예상 판매액 ${formatCashflowAmount(data.totals.forecastAmount)}` : '예측 구간 없음'}</p></div>
      <dl className="grid grid-cols-2 gap-3 text-caption"><div><dt>받은 실제 매출</dt><dd className="num font-bold">{data.coverage.actualDays ? formatCashflowAmount(data.totals.receivedActualAmount) : '해당 없음'}</dd></div><div><dt>확보된 메뉴의 예상 판매액</dt><dd className="num font-bold">{data.coverage.forecastDays ? formatCashflowAmount(data.totals.receivedForecastAmount) : '해당 없음'}</dd></div></dl>
      <p className="text-caption text-ink-sub">실제 수신 {data.coverage.receivedActualDays}/{data.coverage.actualDays}일 · 전체 메뉴 예측 확보 {data.coverage.completeForecastDays}/{data.coverage.forecastDays}일 · 현재 판매 메뉴 {data.coverage.expectedMenus}개<br />{data.coverage.forecastDays === 0 ? '선택 기간은 과거여서 실제 매출만 표시해요.' : data.coverage.availableForecastFrom ? `일부라도 예측이 있는 범위: ${formatSalesDate(data.coverage.availableForecastFrom, true)} – ${formatSalesDate(data.coverage.availableForecastTo, true)} (사이 날짜의 누락 여부는 날짜별로 확인)` : '저장된 예측 없음 · 자료 부족인지 아직 생성되지 않았는지는 확인할 수 없어요.'}</p>
      <p className="text-caption text-ink-sub">날짜별 금액은 원 단위로 반올림해 날짜 표시액을 더하면 기간 합계와 몇 원 다를 수 있어요.</p>
      <SalesForecastChart key={`${range.from}:${range.to}`} model={data} />
      <ul className="list-inside list-disc text-caption leading-relaxed text-ink-sub">{forecastReasonMessages(data.limitations).map((message) => <li key={message}>{message}</li>)}</ul>
      <details className="text-caption text-ink-sub"><summary className="min-h-11 cursor-pointer content-center font-bold">계산 기준 · 날짜별 확보 범위</summary><ul className="list-inside list-disc leading-relaxed">{data.assumptions.map((a) => <li key={a}>{a}</li>)}</ul><p className="mt-2">모델 버전: {data.modelVersions.length ? data.modelVersions.join(', ') : '저장된 예측에서 확인 불가'} · 가격 기준 {formatCashflowSyncedAt(data.priceAsOf)}</p><ul className="mt-2 flex flex-col gap-2">{data.forecast.map((day) => <li key={day.date}>{formatSalesDate(day.date, true)} · 메뉴 {day.receivedMenus}/{day.expectedMenus}개 · {formatCashflowSyncedAt(day.oldestDataAsOf)}{day.latestDataAsOf && day.latestDataAsOf !== day.oldestDataAsOf ? ` ~ ${formatCashflowSyncedAt(day.latestDataAsOf)}` : ''}{day.dataAgeDays != null && ` · ${day.dataAgeDays}일 전 자료`}{day.missingMenuIds.length > 0 && ` · ${day.missingMenuIds.length}개 메뉴 예측 누락`}</li>)}</ul></details>
      <p className="text-caption text-ink-sub">조회 시각 · {formatCashflowSyncedAt(data.asOf)}<br />조회는 저장된 예측을 읽기만 하며 새 모델 실행을 요청하지 않아요.</p>
    </>}
  </Card>
}
