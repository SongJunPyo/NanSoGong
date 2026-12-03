import { useEffect, useState } from 'react'
import { ExternalLink } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import { Card, P, Pill } from '@/components/common/ui'
import { formatCalendarDate, formatCashflowAmount } from '@/utils/format'
import { FINANCE_PERIODS } from '../financeModel'
import { financeGuidanceToday, financeProductUrl } from '../guidance-queries'
import { useFinanceGuidance } from '../queries'

const PURPOSES = [{ value: 'OPERATING', label: '운영자금' }, { value: 'INTERIOR', label: '인테리어' }, { value: 'REFINANCE', label: '기존 대출 갈아타기' }]
const PREREQUISITES = { OPERATING: '개인사업자 해당 여부', INTERIOR: '공사 계약·선급금 납부', REFINANCE: '타행 사업자 무담보 대출 12개월 이상 이용' }
const EMPTY = { SCENARIO_INCOMPLETE: '시연 자료가 부족해 계산할 수 없어요.', NO_SHORTFALL: '운영 기준 위로 유지돼요. 부족 자금용 대출 후보는 표시하지 않아요.', PURPOSE_REQUIREMENT_NOT_MET: '선택한 용도의 필수 조건이 맞지 않아 후보가 없어요.', NO_MATCHING_PRODUCT: '현재 확인한 상품 중 이 용도에 맞는 후보가 없어요.' }
const button = 'min-h-11 rounded-input border border-line px-3 py-2 text-caption font-bold text-woori-deep disabled:opacity-40'

export default function FinanceGuidanceSheet({ open, onClose }) {
  return <Sheet open={open} onOpenChange={(next) => { if (!next) onClose() }} title="자금 상황별 금융 상품 후보" description="실제 계좌와 분리한 예시 자금으로 살펴봐요. 가입 가능 여부를 심사한 결과는 아니에요.">
    {open && <GuidanceContent />}
  </Sheet>
}

function GuidanceContent() {
  const [days, setDays] = useState(7)
  const [purpose, setPurpose] = useState('OPERATING')
  const [prerequisite, setPrerequisite] = useState('UNKNOWN')
  const [today, setToday] = useState(financeGuidanceToday)
  useEffect(() => {
    const timer = setInterval(() => setToday(financeGuidanceToday()), 30000)
    return () => clearInterval(timer)
  }, [])
  const query = useFinanceGuidance({ days, purpose, prerequisite }, today)
  const data = query.isError ? null : query.data
  const projection = data?.projection
  const available = projection?.status === 'AVAILABLE'
  return <div className="flex flex-col gap-4 pb-5">
    <div className="flex flex-wrap gap-2"><Pill>독립 데모 시나리오</Pill><Pill tone="gray">규칙 기반 후보</Pill></div>
    <P small>실제 자금 캘린더·계좌 포함 설정과 관계없는 예시예요. 7일은 부족자금, 30일은 여유자금을 살펴보는 서로 다른 시연 조건이에요.</P>
    <fieldset className="flex flex-wrap gap-2"><legend className="mb-2 text-caption font-bold text-ink">살펴볼 기간</legend>{FINANCE_PERIODS.map((period) => <button key={period.value} type="button" aria-pressed={days === period.value} className={`${button} ${days === period.value ? 'bg-woori-tint' : ''}`} onClick={() => setDays(period.value)}>{period.label}</button>)}</fieldset>
    <label className="flex flex-col gap-2 text-caption font-bold text-ink">자금 용도<select className="min-h-11 w-full rounded-input border border-line bg-white px-3 text-label font-normal" value={purpose} onChange={(event) => { setPurpose(event.target.value); setPrerequisite('UNKNOWN') }}>{PURPOSES.map((item) => <option key={item.value} value={item.value}>{item.label}</option>)}</select></label>
    <label className="flex flex-col gap-2 text-caption font-bold text-ink">시연 조건 · {PREREQUISITES[purpose]}<select className="min-h-11 w-full rounded-input border border-line bg-white px-3 text-label font-normal" value={prerequisite} onChange={(event) => setPrerequisite(event.target.value)}><option value="UNKNOWN">확인하지 않음 · 은행 확인 필요</option><option value="MET">맞는 상황으로 시연</option><option value="NOT_MET">맞지 않는 상황으로 시연</option></select></label>
    <button type="button" className={`${button} self-start`} disabled={query.isFetching} onClick={() => { const next = financeGuidanceToday(); setToday(next); if (next === today) query.refetch() }}>{query.isFetching ? '조회 중…' : '안내 다시 조회'}</button>
    {query.isPending && <Spinner showLabel label="예시 자금과 상품 후보를 조회 중이에요" />}
    {query.isError && <InlineError>{query.error.message}</InlineError>}
    {data && <>
      <p className="text-caption text-ink-sub">예시 기준일 {data.asOfDate} · 이후 {data.days}일</p>
      {available && <Card tone="tint" pad="p-4">
        <p className="text-label font-bold text-ink">{projection.shortfall > 0 ? `${formatCalendarDate(projection.firstShortfallDate)}부터 운영 기준보다 낮아질 수 있어요` : '운영 기준 위로 유지돼요'}</p>
        <dl className="grid grid-cols-2 gap-3 text-caption"><Amount label="시작 잔액" amount={projection.openingBalance} /><Amount label="운영 기준 · 예시" amount={projection.operatingMinimum} /><Amount label={`${formatCalendarDate(projection.minimumDate)} 최저 잔액`} amount={projection.minimumBalance} /><Amount label={projection.shortfall > 0 ? '기준 대비 부족액' : '기준 초과 여유액'} amount={projection.shortfall > 0 ? projection.shortfall : projection.surplus} /></dl>
        <details className="mt-1 text-caption text-ink-sub"><summary className="cursor-pointer py-2 font-bold text-woori-deep">계산 근거 보기</summary><p>시작 잔액 + 예정 정산 − 예정 지출로 계산해요. 최저 잔액에는 시작일도 포함해요.</p><p className="mt-1">정산 {formatCashflowAmount(projection.settlementTotal)} · 지출 {formatCashflowAmount(projection.expenseTotal)} · 마지막 잔액 {formatCashflowAmount(projection.closingBalance)}</p><ul className="mt-2 flex flex-col gap-1">{projection.points.map((point) => <li key={point.date} className="flex flex-wrap justify-between gap-x-2"><span>{formatCalendarDate(point.date)}</span><span>+{formatCashflowAmount(point.settlement)} / −{formatCashflowAmount(point.expense)} → {formatCashflowAmount(point.balance)}</span></li>)}</ul></details>
      </Card>}
      {!data.candidates.length && <p role="status" className="rounded-input bg-surface-muted p-3 text-label text-ink-sub">{EMPTY[data.candidateReason] ?? '표시할 상품 후보가 없어요.'}</p>}
      {data.candidates.map((candidate) => <Candidate key={candidate.productId} candidate={candidate} />)}
      {available && projection.surplus > 0 && <P small>예정 지출을 반영한 최저 잔액에서 운영 기준을 뺀 여유액이에요. 사용할 날짜와 인출 조건을 먼저 확인하고 단기 운용 유형을 살펴보세요. 개별 상품·수익률은 아직 비교하지 않아요.</P>}
      {(data.notices ?? []).map((notice) => <P key={notice} small>{notice}</P>)}
    </>}
  </div>
}

function Amount({ label, amount }) {
  return <div><dt className="text-ink-sub">{label}</dt><dd className="mt-1 break-words text-label font-bold text-ink">{formatCashflowAmount(amount)}</dd></div>
}

function Candidate({ candidate }) {
  const url = financeProductUrl(candidate)
  return <Card tone="line" pad="p-4" gap="gap-3">
    <div><Pill>용도에 맞는 후보</Pill><h3 className="mt-2 text-h2 font-bold text-ink">{candidate.name}</h3></div>
    <P>{candidate.summary}</P>
    <p className="text-caption text-ink-sub">예시 근거: {formatCalendarDate(candidate.evidence.neededOn)}부터 자금 확인 필요 · 운영 기준 대비 최대 {formatCashflowAmount(candidate.evidence.shortfall)} 부족 · 선택한 용도와 상품 용도가 같아요.</p>
    <div className="rounded-input bg-surface-muted p-3"><p className="text-caption font-bold text-ink">은행 확인 필요</p><ul className="mt-1 list-disc space-y-1 pl-4 text-caption text-ink-sub">{candidate.unverifiedConditions.map((condition) => <li key={condition}>{condition}</li>)}</ul></div>
    <p className="text-caption text-ink-sub">상품 정보 확인일 {candidate.checkedOn} · 우리은행 공식 설명</p>
    {url ? <a href={url} target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" className={`${button} inline-flex items-center justify-center gap-2`}>공식 상품 설명 보기 <ExternalLink size={15} aria-hidden="true" /><span className="sr-only">새 창</span></a> : <P small>공식 상품 주소를 확인할 수 없어요.</P>}
  </Card>
}
