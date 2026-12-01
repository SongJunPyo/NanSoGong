import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { Sparkles } from 'lucide-react'
import { ButtonLoading } from '@/components/ui/loading'
import AiThinking from '@/components/common/AiThinking'
import { Pill } from '@/components/common/ui'
import { won } from '@/lib/format'
import { useImproveSuggestion, useImproveSuggestions } from '@/features/menu/queries'
import { IMPROVE_EXCLUDED_LABEL, IMPROVE_REASON_LABEL, costGroupLabel, improveFailureMessage, koreaToday, profitChangeLine, rateText, targetRateText, unitLabel } from '@/features/menu/menuModel'

const Section = ({ title, note, children }) => (
  <section className="flex flex-col gap-2">
    <div><h3 className="text-label font-bold text-ink">{title}</h3>{note && <p className="text-caption text-ink-sub">{note}</p>}</div>
    {children}
  </section>
)
const money = (value) => value == null ? '—' : won(Math.round(Number(value))) + '원'

/** 확인된 사실: 지금 레시피 · 단가 · 목표 원가율로 서버가 다시 계산한 값 */
function Facts({ current, excludedReason }) {
  if (!current) return <p className="rounded-input bg-warning-bg p-3 text-caption text-warning">지금은 원가를 계산할 수 없어요 ({IMPROVE_EXCLUDED_LABEL[excludedReason] ?? excludedReason}). 메뉴 수정에서 레시피와 재료 단가를 확인해 주세요.</p>
  return (
    <div className="flex flex-col gap-2 rounded-input border border-line p-3 text-caption">
      <dl className="grid grid-cols-3 gap-2">
        <div><dt className="text-ink-sub">판매가</dt><dd className="num mt-1 font-bold text-ink">{money(current.price)}</dd></div>
        <div><dt className="text-ink-sub">원가</dt><dd className="num mt-1 font-bold text-ink">{money(current.cost)}</dd></div>
        <div><dt className="text-ink-sub">1개당 이익</dt><dd className="num mt-1 font-bold text-ink">{money(current.grossProfit)}</dd></div>
      </dl>
      <p className="text-ink">원가율 <strong className="num">{rateText(current.costRate)}</strong> · 목표 <strong className="num">{targetRateText(current.targetCostRate)}</strong> <span className="text-ink-sub">({costGroupLabel(current.costGroup)}{current.targetCostRateDefault ? ', 기본값' : ''})</span></p>
      <p className="text-ink-sub">1개당 이익 {profitChangeLine(current, money)}{current.previousPrice != null && Number(current.previousPrice) !== Number(current.price) ? ` · 28일 전 판매가 ${money(current.previousPrice)}` : ''}</p>
      {current.reasons.length > 0
        ? <div className="flex flex-wrap gap-1.5">{current.reasons.map((reason) => <Pill key={reason} tone="amber">{IMPROVE_REASON_LABEL[reason] ?? reason}</Pill>)}</div>
        : <p className="text-ink-sub">지금은 원가율과 이익이 목표 안에 있어요.</p>}
    </div>
  )
}

/** 추천 당시 재료 단가 변화 (evidence.lines, Python 이 맥락 값을 그대로 옮긴 것). 오른 재료만 */
function RaisedItems({ evidence }) {
  const lines = (evidence?.lines ?? []).filter((line) => line.previousUnitCost != null && line.unitCost != null && Number(line.unitCost) !== Number(line.previousUnitCost))
  if (lines.length === 0) return <p className="text-caption text-ink-sub">추천 당시 28일 사이 단가가 바뀐 재료는 없었어요.</p>
  return (
    <ul className="flex flex-col gap-1 text-caption text-ink">
      {lines.map((line) => <li key={line.itemId ?? line.itemName}>· {line.itemName} 1{unitLabel(line.unit)}당 <span className="num">{Number(line.previousUnitCost)}원 → {Number(line.unitCost)}원</span></li>)}
    </ul>
  )
}

/** 참고 판매가 (서버 계산: 지금 원가 ÷ 목표 원가율, 100원 단위). AI 가 만든 금액이 아니다 */
function ReferencePrice({ detail }) {
  if (detail.referencePrice == null) return <p className="text-caption text-ink-sub">원가를 계산할 수 없어 참고 판매가를 만들지 못했어요.</p>
  return (
    <div className="flex flex-col gap-2 rounded-input border border-line p-3 text-caption">
      <dl className="grid grid-cols-3 gap-2">
        <div><dt className="text-ink-sub">참고 판매가</dt><dd className="num mt-1 font-bold text-woori-deep">{money(detail.referencePrice)}</dd></div>
        <div><dt className="text-ink-sub">그 가격의 원가율</dt><dd className="num mt-1 font-bold text-ink">{rateText(detail.referenceCostRate)}</dd></div>
        <div><dt className="text-ink-sub">1개당 이익</dt><dd className="num mt-1 font-bold text-ink">{money(detail.referenceGrossProfit)}</dd></div>
      </dl>
      <p className="text-ink-sub">참고 판매가 = 지금 원가 ÷ 목표 원가율 {targetRateText(detail.current?.targetCostRate)}, 100원 단위 반올림. 주변 가격 · 손님 반응은 따로 확인해 주세요.</p>
    </div>
  )
}

const RUNNING_TEXT = {
  STARTING: '추천을 요청하고 있어요…',
  PENDING: 'AI 작업을 접수했어요. 곧 시작해요…',
  RUNNING: 'AI가 원가 변화를 보고 개선 방향을 정리하고 있어요…',
}

/**
 * 추천받기: 받은 추천이 없을 때는 기본 버튼, 이미 있으면 맨 아래 작은 '다시 추천받기'.
 * 작업은 한 번에 한 메뉴만 (다른 메뉴가 진행 중이면 누를 수 없다). 진행 · 실패는 서버 상태 코드대로 보여 준다
 */
function RequestPanel({ menuId, suggest, again }) {
  const mine = suggest.menuId === menuId
  const running = mine && suggest.running
  const failed = mine && (suggest.status === 'FAILED' || suggest.status === 'CANCELED')
  const busyElsewhere = suggest.running && !mine
  return (
    <div className="flex flex-col gap-2">
      {running && <div className="flex justify-center py-1"><AiThinking state="composing" showLabel label={RUNNING_TEXT[suggest.status] ?? '개선 방향을 정리하고 있어요…'} /></div>}
      {failed && <p role="alert" className="rounded-input bg-danger-bg p-3 text-caption text-danger">{improveFailureMessage(suggest.job?.errorCode)}</p>}
      {mine && suggest.error && <p role="alert" className="text-caption text-danger">{suggest.error.message}</p>}
      {busyElsewhere && <p className="text-caption text-ink-sub">다른 메뉴의 추천이 진행 중이에요. 끝난 뒤 추천받을 수 있어요.</p>}
      {again
        ? !running && <button type="button" disabled={busyElsewhere} onClick={() => suggest.start(menuId)} className="min-h-11 self-start px-1 text-caption font-bold text-woori-deep underline disabled:opacity-50">다시 추천받기</button>
        : <ButtonLoading loading={running} loadingText="AI가 추천하는 중..." disabled={busyElsewhere} onClick={() => suggest.start(menuId)}><Sparkles size={16} aria-hidden="true" />AI 개선 추천받기</ButtonLoading>}
    </div>
  )
}

function SuggestionBody({ menuId, suggestionId }) {
  const navigate = useNavigate()
  const detail = useImproveSuggestion(menuId, suggestionId)
  if (detail.error) return <p role="alert" className="text-label text-danger">{detail.error.message}</p>
  if (!detail.data) return <p role="status" className="py-6 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>
  const data = detail.data
  return (
    <div className="flex flex-col gap-5">
      <Section title="확인된 사실" note="지금 레시피 · 재료 단가 · 목표 원가율로 다시 계산했어요.">
        <Facts current={data.current} excludedReason={data.excludedReason} />
      </Section>
      <Section title="원가가 오른 재료" note={data.evidence?.baseDate ? `추천 당시(${data.evidence.baseDate}) 28일 전과 비교` : '추천 당시 기준'}>
        <RaisedItems evidence={data.evidence} />
      </Section>
      <Section title="AI 제안" note="AI가 쓴 개선 방향이에요. 매장 상황에 맞는지 확인하고 결정해 주세요.">
        <p className="whitespace-pre-line rounded-input bg-woori-tint p-3 text-label leading-relaxed text-ink">{data.direction}</p>
        <p className="text-caption text-ink">{data.suggestedName ? <>새 이름 제안: <strong>{data.suggestedName}</strong></> : '이름은 그대로 두는 것을 제안했어요.'}</p>
      </Section>
      <Section title="참고 판매가">
        <ReferencePrice detail={data} />
      </Section>
      <div className="flex flex-col gap-2 border-t border-line pt-4">
        <p className="text-caption text-ink-sub">추천을 확인해도 메뉴 · 레시피 · 판매가는 바뀌지 않아요. 바꾸려면 메뉴 수정에서 직접 고쳐 주세요.</p>
        {data.menuDeleted
          ? <p className="text-label text-ink-sub">삭제한 메뉴라 수정할 수 없어요. 메뉴 기록에서 먼저 복구해 주세요.</p>
          : <button type="button" onClick={() => navigate(`/menu/${menuId}/edit`)} className="min-h-[52px] rounded-button bg-woori-deep text-label font-bold text-white hover:bg-woori-blue focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">메뉴 수정하기</button>}
      </div>
    </div>
  )
}

/**
 * 한 메뉴의 개선 추천 (UF-16 3단계, #138): 받은 추천 중 하나를 골라 확인된 사실 · AI 제안 · 참고 판매가를 본다.
 * 받은 추천이 없을 때만 추천받기 버튼을 크게 보여 준다 (있으면 맨 아래 작은 '다시 추천받기').
 * 승인 · 보류 · 반려가 없다. 수정은 '메뉴 수정하기'로 메뉴 관리(UF-15)에서 한다.
 */
export default function MenuImproveDetail({ menuId, initialSuggestionId = null, suggest }) {
  const list = useImproveSuggestions(menuId)
  const [picked, setPicked] = useState(initialSuggestionId)
  if (list.error) return <p role="alert" className="text-label text-danger">{list.error.message}</p>
  if (!list.data) return <p role="status" className="py-6 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>
  if (list.data.length === 0) return (
    <div className="flex flex-col gap-3 pb-4">
      <p className="text-label text-ink-sub">아직 받은 개선 추천이 없어요. 원가 변화를 보고 AI가 개선 방향 · 새 이름을 제안해요. 추천을 받아도 메뉴는 바뀌지 않아요.</p>
      <RequestPanel menuId={menuId} suggest={suggest} again={false} />
    </div>
  )
  const selected = list.data.some((row) => row.suggestionId === picked) ? picked : list.data[0].suggestionId
  return (
    <div className="flex flex-col gap-4 pb-4">
      {list.data.length > 1 && <label className="flex flex-col gap-1.5 text-caption font-medium text-ink-sub">받은 추천 ({list.data.length}개, 최근 것부터)
        <select value={selected} onChange={(event) => setPicked(Number(event.target.value))} className="h-11 rounded-input border border-line bg-surface-muted px-3 text-label text-ink">
          {list.data.map((row, index) => <option key={row.suggestionId} value={row.suggestionId}>{koreaToday(new Date(row.createdAt))}{index === 0 ? ' (최근)' : ''}{row.suggestedName ? ' · ' + row.suggestedName : ''}</option>)}
        </select>
      </label>}
      <SuggestionBody key={selected} menuId={menuId} suggestionId={selected} />
      <RequestPanel menuId={menuId} suggest={suggest} again />
    </div>
  )
}
