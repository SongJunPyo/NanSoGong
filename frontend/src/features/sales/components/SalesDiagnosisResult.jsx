import { useState } from 'react'
import { useSalesPeriod } from '../queries'
import { formatSalesRate } from '../salesModel'
import { diagnosisDelta, diagnosisFactorLevel, diagnosisHeadline, diagnosisHours, diagnosisNumber, diagnosisPeak, diagnosisPeriodLabel, diagnosisTone, diagnosisValue } from '../salesDiagnosisModel'
import SalesDiagnosisChart from './SalesDiagnosisChart'

const METRICS = [{ key: 'salesAmount', label: '매출' }, { key: 'orderCount', label: '주문 수' }, { key: 'averageOrderValue', label: '객단가' }]
const FACTOR_STYLES = {
  PRIMARY: { card: 'bg-danger-bg', text: 'text-danger', badge: '주요', badgeClass: 'bg-danger text-white' },
  CHANGED: { card: 'bg-woori-tint', text: 'text-woori-blue', badge: '변화', badgeClass: 'bg-woori-blue/10 text-woori-deep' },
  SIMILAR: { card: 'bg-surface-muted', text: 'text-ink-sub', badge: '비슷함', badgeClass: 'bg-line text-ink-sub' },
  UNAVAILABLE: { card: 'bg-surface-muted', text: 'text-ink-sub' },
}

/** 숫자·시간대는 공개 매출 집계, 원인·근거는 저장된 DIAGNOSIS 결과를 사용한다. */
export default function SalesDiagnosisResult({ result, period, enabled, stale }) {
  const selectedPeriod = result.period ?? period
  const compare = result.comparePeriod
  const hasComparison = Boolean(compare?.from && compare?.to)
  const summary = useSalesPeriod({ from: selectedPeriod.from, to: selectedPeriod.to, groupBy: 'HOUR', compareFrom: compare?.from, compareTo: compare?.to }, enabled)
  const comparison = useSalesPeriod({ from: compare?.from, to: compare?.to, groupBy: 'HOUR' }, enabled && hasComparison)
  const [metric, setMetric] = useState('salesAmount')
  const data = summary.data
  const compared = hasComparison ? data?.comparison : null
  const change = compared?.salesAmount
  const amount = diagnosisNumber(change?.amount)
  const hours = diagnosisHours(data?.trend, hasComparison ? comparison.data?.trend : [], metric)
  const peak = diagnosisPeak(hours, compared?.[metric]?.amount)
  const possible = (result.causes ?? []).filter((cause) => cause.kind !== 'OBSERVED')
  const observed = (result.causes ?? []).filter((cause) => cause.kind === 'OBSERVED')
  const primaryCause = possible[0] ?? observed[0]
  const ready = !summary.isPending && !summary.isError
  const compareError = hasComparison && comparison.isError ? comparison.error : null
  const retry = () => { summary.refetch(); if (hasComparison) comparison.refetch() }
  const label = metric === 'salesAmount' ? '매출' : '주문 수'

  return <div className="flex min-w-0 flex-col gap-4 sm:gap-5">
    {summary.isError && <div role="alert" className="rounded-xl bg-danger-bg p-3 text-caption text-danger">{summary.error.message}<button type="button" onClick={retry} className="ml-2 min-h-11 font-bold underline">매출 다시 조회</button></div>}
    {summary.isPending ? <p role="status" className="rounded-xl bg-surface-muted p-4 text-caption text-ink-sub">비교할 매출 자료를 불러오고 있어요.</p> : ready && <>
      <section aria-label="매출 변화 요약" className="pt-1">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="text-[23px] font-bold leading-snug tracking-tight text-ink sm:text-[30px]">{diagnosisHeadline(change)}</h3>
          {diagnosisNumber(change?.rate) != null && <span className={`rounded-lg px-2 py-1 text-[15px] font-bold sm:text-xl ${amount > 0 ? 'bg-danger-bg text-danger' : amount < 0 ? 'bg-woori-tint text-woori-blue' : 'bg-surface-muted text-ink-sub'}`}>{formatSalesRate(change)}</span>}
        </div>
        {!hasComparison && <p className="mt-2 text-[13px] leading-relaxed text-ink-sub sm:text-label">이 진단에는 비교 기간이 없어 비교할 수 없어요.</p>}
      </section>
      <section aria-label="매출·주문 수·객단가 비교" className="grid min-w-0 grid-cols-3 divide-x divide-line rounded-2xl bg-surface-muted px-1 py-3 sm:px-2 sm:py-4">
        {METRICS.map(({ key, label: title }) => {
          const difference = compared?.[key]
          const delta = diagnosisNumber(difference?.amount)
          return <div key={key} className="min-w-0 px-2 sm:px-4">
            <h4 className="text-[11px] text-ink-sub sm:text-label">{title}</h4>
            <strong className="num mt-1 block whitespace-nowrap text-[clamp(12px,4vw,16px)] leading-tight font-bold tracking-tight text-ink">{diagnosisValue(data?.totals?.[key], key)}</strong>
            <p className={`mt-1.5 text-[11px] font-semibold sm:text-label ${diagnosisTone(delta)}`}>{key === 'salesAmount' && diagnosisNumber(difference?.rate) != null && delta !== 0 ? `${delta > 0 ? '▲' : '▼'} ${Math.abs(Number(difference.rate)).toFixed(1)}%` : diagnosisDelta(delta, key)}</p>
            <p className="mt-1 break-words text-[10px] leading-relaxed text-ink-sub sm:text-caption">{hasComparison ? `이전 ${diagnosisValue(compared?.totals?.[key], key)}` : '비교 기간 없음'}</p>
          </div>
        })}
      </section>
    </>}

    {hasComparison && <section aria-labelledby="diagnosis-chart-title" className="min-w-0">
      <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
        <h3 id="diagnosis-chart-title" className="text-[17px] font-bold text-ink sm:text-h2">어느 시간에 달라졌나요?</h3>
        <div role="group" aria-label="진단 차트 표시 기준" className="inline-flex shrink-0 rounded-lg border border-line bg-white p-0.5">
          {[{ value: 'salesAmount', label: '매출' }, { value: 'orderCount', label: '주문 수' }].map((item) => <button key={item.value} type="button" aria-pressed={metric === item.value} onClick={() => setMetric(item.value)} className={`min-h-9 cursor-pointer rounded-md border px-3 text-[12px] font-semibold transition-colors focus-visible:outline-2 focus-visible:outline-woori-blue sm:px-5 sm:text-caption ${metric === item.value ? 'border-woori-blue bg-woori-tint text-woori-deep' : 'border-transparent text-ink-sub hover:bg-surface-muted'}`}>{item.label}</button>)}
        </div>
      </div>
      {summary.isPending || comparison.isPending ? <p role="status" className="py-14 text-center text-caption text-ink-sub">시간대별 비교를 불러오고 있어요.</p>
        : summary.isError || compareError ? <div role="alert" className="rounded-xl bg-surface-muted p-4 text-caption text-ink-sub">{compareError?.message ?? '시간대별 비교를 불러오지 못했어요.'}<button type="button" onClick={retry} className="ml-2 min-h-11 font-bold text-woori-deep">다시 조회</button></div>
          : <SalesDiagnosisChart key={metric} hours={hours} metric={metric} totalChange={compared?.[metric]?.amount} currentLabel={diagnosisPeriodLabel(selectedPeriod)} previousLabel={diagnosisPeriodLabel(compare)} />}
    </section>}

    {ready && hasComparison && !compareError && !comparison.isPending && peak && <section aria-label="핵심 변화" className="rounded-2xl bg-woori-tint p-3 sm:p-4">
      <span className="inline-flex rounded-md bg-woori-blue/10 px-2 py-1 text-[11px] font-bold text-woori-deep">핵심 변화</span>
      <h3 className="mt-1 text-[16px] font-bold leading-snug text-ink sm:text-h2">{peak.share != null ? `${label} ${peak.delta > 0 ? '증가' : '감소'}의 ${peak.share}%가 ${peak.label}에 집중됐어요` : `${peak.label} ${label} 변화가 가장 컸어요`}</h3>
      <p className="mt-1 text-[12px] leading-relaxed text-ink-sub sm:text-caption">{peak.label} {diagnosisDelta(peak.delta, metric).replace(/[▲▼] /, '')} · 전체 {diagnosisDelta(compared?.[metric]?.amount, metric).replace(/[▲▼] /, '')}</p>
    </section>}

    <section aria-labelledby="diagnosis-cause-title" className="rounded-2xl border border-line p-4">
      <h3 id="diagnosis-cause-title" className="inline-flex rounded-md bg-woori-blue/10 px-2 py-1 text-[11px] font-bold text-woori-deep">가능한 요인</h3>
      <p className="mt-2 text-[15px] font-bold leading-relaxed text-ink">{primaryCause?.observed ?? '원인을 설명할 자료가 아직 부족해요.'}</p>
      {ready && hasComparison && <dl aria-label="주문 수·객단가 변화" className="mt-3 grid grid-cols-2 gap-2">
        {METRICS.slice(1).map(({ key, label: title }) => {
          const difference = compared?.[key]
          const rate = diagnosisNumber(difference?.rate)
          const otherKey = key === 'orderCount' ? 'averageOrderValue' : 'orderCount'
          const style = FACTOR_STYLES[diagnosisFactorLevel(rate, compared?.[otherKey]?.rate)]
          return <div key={key} className={`min-w-0 rounded-xl px-3 py-2.5 ${style.card}`}>
            <dt className="flex items-center justify-between gap-1 text-[11px] text-ink-sub">{title}{style.badge && <span className={`shrink-0 rounded-md px-1.5 py-0.5 text-[10px] font-bold ${style.badgeClass}`}>{style.badge}</span>}</dt>
            <dd className="num mt-1 flex flex-wrap items-baseline gap-x-1 text-[13px] font-bold leading-snug text-ink"><span className="whitespace-nowrap">{diagnosisValue(compared?.totals?.[key], key)}</span><span aria-hidden="true">→</span><span className="sr-only">에서</span><span className="whitespace-nowrap">{diagnosisValue(data?.totals?.[key], key)}</span></dd>
            <dd className={`num mt-0.5 text-[12px] font-semibold ${style.text}`}>{rate == null ? '비교 불가' : `${rate > 0 ? '▲ ' : rate < 0 ? '▼ ' : ''}${Math.abs(rate).toFixed(1)}%`}</dd>
          </div>
        })}
      </dl>}
      {primaryCause?.basis && <div className="mt-4 border-t border-line pt-3">
        <p className="text-[12px] font-bold text-woori-deep">이렇게 판단했어요</p>
        <p className="mt-1 text-[13px] leading-relaxed text-ink-sub">{primaryCause.basis}</p>
      </div>}
    </section>
    {stale && <p className="text-[11px] leading-relaxed text-warning">진단 뒤 자료가 바뀌었어요. 차트·수치는 현재 매출 자료, 원인 설명은 저장된 진단 기준이에요.</p>}
  </div>
}
