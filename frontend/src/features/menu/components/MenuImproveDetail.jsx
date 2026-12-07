import { useState } from 'react'
import { won } from '@/lib/format'
import { useImproveSuggestion, useImproveSuggestions } from '../queries'
import { IMPROVE_EXCLUDED_LABEL, improveDirectionSummary, koreaToday, rateText, targetRateText, unitLabel } from '../menuModel'

const money = (value) => value == null ? '—' : `${won(Math.round(Number(value)))}원`
const Section = ({ title, children }) => <section className="space-y-2"><h3 className="text-label font-bold text-ink">{title}</h3>{children}</section>

function Facts({ current, excludedReason }) {
  if (!current) return <p className="rounded-input bg-warning-bg p-3 text-caption text-warning">현재 원가 확인이 필요해요. {IMPROVE_EXCLUDED_LABEL[excludedReason] ?? excludedReason}</p>
  return <div className="space-y-3 rounded-card bg-surface-muted p-3">
    <dl className="grid grid-cols-3 gap-2">{[['판매가', current.price], ['재료 원가', current.cost], ['1개당 이익', current.grossProfit]].map(([label, value]) => <div key={label} className="min-w-0"><dt className="text-[11px] text-ink-sub">{label}</dt><dd className="num mt-1 break-words text-[15px] font-bold text-ink">{money(value)}</dd></div>)}</dl>
    <div className="flex items-center justify-between gap-2 border-t border-line pt-3 text-caption"><span className="text-ink-sub">현재 원가율 <strong className={`num ml-1 ${Number(current.costRate) > Number(current.targetCostRate) ? 'text-danger' : 'text-ink'}`}>{rateText(current.costRate)}</strong></span><span className="text-ink-sub">목표 <strong className="num ml-1 text-woori-deep">{targetRateText(current.targetCostRate)}</strong></span></div>
  </div>
}

function MaterialChanges({ evidence }) {
  const lines = evidence?.lines ?? []
  const known = lines.filter((line) => line.unitCost != null && line.previousUnitCost != null)
  const changed = known.filter((line) => Number(line.unitCost) !== Number(line.previousUnitCost))
  return <div className="rounded-card border border-line p-3 text-caption">
    <p className="font-semibold text-ink">{!known.length ? '비교할 단가 자료가 없어요.' : changed.length ? `단가가 바뀐 재료 ${changed.length}개` : '확인된 재료의 단가 변동이 없어요.'}</p>
    {changed.length > 0 && <ul className="mt-2 space-y-2">{changed.map((line) => <li key={line.itemId ?? line.itemName} className="flex flex-wrap justify-between gap-1"><span className="text-ink-sub">{line.itemName} · 1{unitLabel(line.unit)}</span><span className="num font-semibold text-ink">{Number(line.previousUnitCost)}원 → {Number(line.unitCost)}원</span></li>)}</ul>}
    {known.length < lines.length && <p className="mt-2 text-[11px] text-ink-sub">일부 재료는 이전 단가를 확인할 수 없어요.</p>}
    <p className="mt-2 text-[10px] text-ink-sub">{evidence?.baseDate ? `${evidence.baseDate} 추천 당시 · ` : '추천 당시 · '}최근 28일 비교</p>
  </div>
}

function Direction({ text, suggestedName, current }) {
  const short = improveDirectionSummary(text ?? '')
  const problem = current?.reasons?.includes('COST_RATE_OVER_TARGET') ? `원가율 ${rateText(current.costRate)}가 목표 ${targetRateText(current.targetCostRate)}보다 높아요.` : current?.reasons?.includes('PROFIT_DROPPED') ? '1개당 이익이 줄어 개선이 필요해요.' : null
  return <div className="rounded-card bg-surface-muted p-3 text-[13px] leading-relaxed text-ink">
    {problem && <p className="mb-2 font-semibold">{problem}</p>}
    <p>{short || '받은 개선 방향이 없어요.'}</p>
    {suggestedName && <p className="mt-2 text-caption text-ink-sub">새 이름 제안 · <strong className="text-ink">{suggestedName}</strong></p>}
  </div>
}

/** 판매가·예상 원가율·이익은 현재 원가로 서버가 계산한 참고 값만 표시한다. */
function ReferencePrice({ detail }) {
  const current = detail.current
  return <div className="rounded-card bg-woori-tint p-4">
    <dl className="grid grid-cols-2 gap-3"><div className="min-w-0"><dt className="text-[11px] text-ink-sub">현재 판매가</dt><dd className="num mt-1 text-[19px] font-bold tracking-tight text-ink">{money(current?.price)}</dd></div><div className="min-w-0"><dt className="text-[11px] text-ink-sub">목표 {targetRateText(current?.targetCostRate)} 기준</dt><dd className="num mt-1 text-[19px] font-bold tracking-tight text-ink">{money(detail.referencePrice)}</dd></div></dl>
    {detail.referencePrice == null ? <p className="mt-3 text-caption text-ink-sub">현재 원가를 확인하면 계산 가격을 볼 수 있어요.</p> : <>
      <p className="num mt-3 text-[11px] leading-relaxed text-ink-sub">재료 원가 {money(current?.cost)} ÷ 목표 원가율 {targetRateText(current?.targetCostRate)}<span className="ml-1">· 100원 단위 반올림</span></p>
      <dl className="mt-3 grid grid-cols-2 gap-3 border-t border-woori-blue/10 pt-3"><div><dt className="text-[11px] text-ink-sub">계산 가격의 원가율</dt><dd className="num mt-1 text-label font-bold text-ink">{rateText(detail.referenceCostRate)}</dd></div><div><dt className="text-[11px] text-ink-sub">계산 가격의 이익 / 1개</dt><dd className="num mt-1 text-label font-bold text-ink">{money(detail.referenceGrossProfit)}</dd></div></dl>
      <p className="mt-3 text-[11px] leading-relaxed text-ink-sub">목표를 맞추기 위한 계산값이며, 시장 가격을 반영한 추천가는 아니에요.</p>
    </>}
  </div>
}

function SuggestionBody({ menuId, suggestionId }) {
  const detail = useImproveSuggestion(menuId, suggestionId)
  if (detail.error) return <div role="alert" className="text-caption text-danger">{detail.error.message}<button type="button" onClick={() => detail.refetch()} className="ml-2 min-h-8 font-bold underline">다시 조회</button></div>
  if (!detail.data) return <p role="status" className="py-6 text-center text-caption text-ink-sub">추천을 불러오고 있어요…</p>
  const data = detail.data
  return <div className="space-y-5">
    <Section title="현재 원가 현황"><Facts current={data.current} excludedReason={data.excludedReason} /></Section>
    <Section title="재료 단가 확인"><MaterialChanges evidence={data.evidence} /></Section>
    <Section title="AI 개선 제안"><Direction current={data.current} text={data.direction} suggestedName={data.suggestedName} /></Section>
    <Section title="목표 원가율 기준 가격"><ReferencePrice detail={data} /></Section>
  </div>
}

export function MenuImproveSuggestionDetail({ menuId, suggestionId }) {
  return <div className="pb-4"><SuggestionBody key={suggestionId} menuId={menuId} suggestionId={suggestionId} /></div>
}

export default function MenuImproveDetail({ menuId, initialSuggestionId = null }) {
  const list = useImproveSuggestions(menuId)
  const [picked, setPicked] = useState(initialSuggestionId)
  if (list.error) return <p role="alert" className="text-label text-danger">{list.error.message}</p>
  if (!list.data) return <p role="status" className="py-6 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>
  if (!list.data.length) return <p className="text-caption text-ink-sub">받은 추천이 없어요.</p>
  const selected = list.data.some((row) => row.suggestionId === picked) ? picked : list.data[0].suggestionId
  return <div className="space-y-4 pb-4">
    {list.data.length > 1 && <details className="text-caption text-ink-sub"><summary className="min-h-8 cursor-pointer">이전 추천 보기</summary><select aria-label="받은 추천 버전" value={selected} onChange={(event) => setPicked(Number(event.target.value))} className="mt-2 h-10 w-full rounded-input bg-surface-muted px-3 text-ink">{list.data.map((row, index) => <option key={row.suggestionId} value={row.suggestionId}>{koreaToday(new Date(row.createdAt))}{index === 0 ? ' (최근)' : ''}</option>)}</select></details>}
    <SuggestionBody key={selected} menuId={menuId} suggestionId={selected} />
  </div>
}
