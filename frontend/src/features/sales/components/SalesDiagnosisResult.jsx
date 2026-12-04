import { useState } from 'react'
import { ChevronRight } from 'lucide-react'
import { useSalesPeriod } from '../queries'
import { formatSalesRate, salesConnectionNotice, salesReceivedLabel } from '../salesModel'
import { formatAnalysisAsOf, formatAnalysisFinishedAt, missingLabels } from '../salesAnalysisModel'
import { diagnosisDelta, diagnosisHeadline, diagnosisHours, diagnosisNumber, diagnosisPeak, diagnosisPeriodLabel, diagnosisSubtitle, diagnosisTone, diagnosisValue } from '../salesDiagnosisModel'
import SalesAnalysisCauses from './SalesAnalysisCauses'
import SalesDiagnosisChart from './SalesDiagnosisChart'

const METRICS = [{ key: 'salesAmount', label: '매출' }, { key: 'orderCount', label: '주문 수' }, { key: 'averageOrderValue', label: '객단가' }]

/** 숫자·시간대는 공개 매출 집계, 원인·근거는 저장된 DIAGNOSIS 결과를 사용한다. */
export default function SalesDiagnosisResult({ result, period, enabled, stale, finishedAt }) {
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
  const primaryCause = possible[0]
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
        <p className="mt-2 text-[13px] leading-relaxed text-ink-sub sm:text-label">{hasComparison ? diagnosisSubtitle(compared) : '이 진단에는 비교 기간이 없어 비교할 수 없어요.'}</p>
      </section>
      <section aria-label="매출·주문 수·객단가 비교" className="grid min-w-0 grid-cols-3 divide-x divide-line rounded-2xl bg-surface-muted px-1 py-3 sm:px-2 sm:py-4">
        {METRICS.map(({ key, label: title }) => {
          const difference = compared?.[key]
          const delta = diagnosisNumber(difference?.amount)
          return <div key={key} className="min-w-0 px-2 sm:px-4">
            <h4 className="text-[11px] text-ink-sub sm:text-label">{title}</h4>
            <strong className="mt-1 block break-words text-[clamp(13px,3.8vw,25px)] leading-tight font-bold tracking-tight text-ink">{diagnosisValue(data?.totals?.[key], key)}</strong>
            <p className={`mt-1.5 text-[11px] font-semibold sm:text-label ${diagnosisTone(delta)}`}>{key === 'salesAmount' && diagnosisNumber(difference?.rate) != null && delta !== 0 ? `${delta > 0 ? '▲' : '▼'} ${Math.abs(Number(difference.rate)).toFixed(1)}%` : diagnosisDelta(delta, key)}</p>
            <p className="mt-1 break-words text-[10px] leading-relaxed text-ink-sub sm:text-caption">{hasComparison ? `이전 ${diagnosisValue(compared?.totals?.[key], key)}` : '비교 기간 없음'}</p>
          </div>
        })}
      </section>
      <div aria-label="현재 매출 자료 수신 상태" className="space-y-1 text-[11px] leading-relaxed text-ink-sub sm:text-caption">
        <p>분석 기간 · {salesReceivedLabel(data)}</p>
        {salesConnectionNotice(data?.connections) && <p className="text-warning">{salesConnectionNotice(data?.connections)}</p>}
        {hasComparison && comparison.data && !compareError && <p>비교 기간 · {salesReceivedLabel(comparison.data)}</p>}
      </div>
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
      <p className="mt-1 text-[10px] text-ink-sub sm:text-[11px]">시간대별 조회 자료로 계산한 참고값이에요.</p>
    </section>}

    <section aria-labelledby="diagnosis-cause-title" className="rounded-2xl border border-line p-3 sm:p-4">
      <h3 id="diagnosis-cause-title" className="text-[18px] font-bold text-ink sm:text-h2">가능한 원인</h3>
      {primaryCause ? <>
        <span className="mt-2 inline-flex rounded-md bg-woori-tint px-2 py-1 text-[11px] font-bold text-woori-deep">가능한 요인</span>
        <p className="mt-1 text-[16px] font-bold leading-relaxed text-ink sm:text-h2">{primaryCause.observed}</p>
        {ready && hasComparison && <dl className="mt-3 divide-y divide-line rounded-xl bg-surface-muted px-3 text-[12px] sm:text-label">
          {METRICS.slice(1).map(({ key, label: title }) => <div key={key} className="flex flex-wrap items-center justify-between gap-x-3 py-1.5"><dt className="text-ink-sub">{title}</dt><dd className="font-medium text-ink">{diagnosisValue(compared?.totals?.[key], key)} → {diagnosisValue(data?.totals?.[key], key)}</dd></div>)}
        </dl>}
        <p className="mt-3 text-[12px] font-bold text-woori-deep sm:text-caption">이렇게 판단했어요</p>
        <p className="mt-0.5 text-[12px] leading-relaxed text-ink sm:text-label">{primaryCause.basis || '이 요인의 상세 근거는 제공되지 않았어요.'}</p>
      </> : <p className="mt-2 text-[13px] leading-relaxed text-ink-sub">{observed[0]?.observed ?? '원인을 설명할 자료가 아직 부족해요.'}</p>}
      <p className="mt-2 text-[10px] leading-relaxed text-ink-sub sm:text-[11px]">함께 나타난 변화이며 확정된 원인은 아니에요.</p>
      <details className="group mt-1">
        <summary className="flex min-h-10 cursor-pointer list-none items-center justify-end gap-1 text-[11px] font-bold text-woori-deep marker:hidden focus-visible:outline-2 focus-visible:outline-woori-blue sm:text-caption">분석 근거 자세히<ChevronRight size={15} aria-hidden="true" className="transition-transform group-open:rotate-90" /></summary>
        <div className="mt-1 flex flex-col gap-3 border-t border-line pt-3">
          <SalesAnalysisCauses causes={result.causes} showBasis />
          {result.missing?.length > 0 && <ul aria-label="분석 자료 확인 안내" className="list-disc pl-4 text-caption text-ink-sub">{missingLabels(result.missing).map((line) => <li key={line}>{line}</li>)}</ul>}
          <p className="text-[11px] leading-relaxed text-ink-sub">{[finishedAt && formatAnalysisFinishedAt(finishedAt), formatAnalysisAsOf(result.dataAsOf)].filter(Boolean).join(' · ')}</p>
        </div>
      </details>
    </section>
    {stale && <p className="text-[11px] leading-relaxed text-warning">진단 뒤 자료가 바뀌었어요. 차트·수치는 현재 매출 자료, 원인 설명은 저장된 진단 기준이에요.</p>}
  </div>
}
