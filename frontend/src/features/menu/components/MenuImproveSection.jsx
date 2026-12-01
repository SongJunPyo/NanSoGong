import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Sparkles } from 'lucide-react'
import { Card, Pill } from '@/components/common/ui'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import AiThinking from '@/components/common/AiThinking'
import { won } from '@/lib/format'
import { useImproveCandidates, useImproveSuggestions, useMenuActions, useMenuImproveSuggest, useMenuSetting } from '@/features/menu/queries'
import {
  COST_GROUPS, IMPROVE_EXCLUDED_LABEL, IMPROVE_REASON_LABEL, categoryGroupText, groupCostRatesError, groupCostRatesForm, improveFailureMessage, profitChangeLine, rateText, targetRateText, toGroupCostRates,
} from '@/features/menu/menuModel'
import MenuImproveDetail from './MenuImproveDetail'

const SECONDARY = 'min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-ink hover:bg-surface-muted disabled:opacity-50'
// 후보 카드의 작은 버튼 (높이 36px). 화면 맨 위 · 설정의 버튼은 기본 크기를 쓴다
const SMALL_PRIMARY = 'inline-flex h-9 items-center gap-1 rounded-input bg-woori-deep px-3 text-caption font-bold text-white hover:bg-woori-blue focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue disabled:opacity-50'
const SMALL_SECONDARY = 'inline-flex h-9 items-center rounded-input border border-line bg-white px-3 text-caption font-bold text-ink hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue'
const RUNNING_TEXT = {
  STARTING: '추천을 요청하고 있어요…',
  PENDING: 'AI 작업을 접수했어요. 곧 시작해요…',
  RUNNING: 'AI가 원가 변화를 보고 개선 방향을 정리하고 있어요…',
}

/** 그룹별 목표 원가율 (우유 없는 음료 · 우유 든 음료 · 디저트). 빈칸은 매장 기본 원가율을 쓴다 */
function GroupCostRates() {
  const setting = useMenuSetting()
  const action = useMenuActions()
  const [form, setForm] = useState(null)
  const [error, setError] = useState('')
  if (setting.error) return <p role="alert" className="text-caption text-danger">{setting.error.message}</p>
  if (!setting.data) return null
  const base = `${Number(setting.data.targetCostRate)}%${setting.data.isDefault ? ' (기본값)' : ''}`
  const save = async () => {
    const message = groupCostRatesError(form)
    if (message) { setError(message); return }
    setError('')
    try {
      await action.mutateAsync((api, storeId) => api.updateGroupCostRates(storeId, toGroupCostRates(form)))
      setForm(null)
      toast('그룹별 목표 원가율을 저장했어요.')
    } catch (err) { setError(err.message) }
  }
  return (
    <div className="flex flex-col gap-2 rounded-input bg-surface-muted p-3 text-caption text-ink-sub">
      {form === null
        ? <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
          <span>목표 원가율</span>
          {COST_GROUPS.map(({ key, label }) => <span key={key}>{label} <strong className="num text-ink">{setting.data[key] == null ? `기본 ${base}` : rateText(setting.data[key])}</strong></span>)}
          <button type="button" onClick={() => setForm(groupCostRatesForm(setting.data))} className="min-h-11 px-2 font-bold text-woori-deep underline">바꾸기</button>
        </div>
        : <>
          <div className="grid gap-2 sm:grid-cols-3">
            {COST_GROUPS.map(({ key, label }) => <label key={key} className="flex flex-col gap-1">{label} (%)
              <input type="number" step="0.01" min="0.01" max="100" value={form[key]} placeholder={`비우면 기본 ${base}`} onChange={(event) => setForm((current) => ({ ...current, [key]: event.target.value }))} className="h-11 rounded-input border border-line bg-white px-3 text-label text-ink" />
            </label>)}
          </div>
          <p>음료는 기본 레시피에 품목 분류가 '유제품'인 재료가 있으면 우유 든 음료로 봐요. 푸드 카테고리는 디저트예요.</p>
          <div className="flex gap-2">
            <ButtonLoading full={false} className="min-h-11 text-label" loading={action.isPending} loadingText="저장 중..." onClick={save}>저장</ButtonLoading>
            <button type="button" onClick={() => { setForm(null); setError('') }} className={SECONDARY}>취소</button>
          </div>
        </>}
      {error && <p role="alert" className="text-danger">{error}</p>}
    </div>
  )
}

/**
 * 후보 한 줄: 확인된 사실(원가율 · 이익 변화 · 이유)과 작은 버튼. 휴대폰에서 목록이 길어지지 않게 버튼을 이유 줄 옆에 작게 둔다.
 * '받은 추천'은 그 메뉴에 받은 추천이 있을 때만 보인다.
 */
function Candidate({ target, suggest, onOpen }) {
  const received = useImproveSuggestions(target.menuId)
  const count = received.data?.length ?? 0
  const mine = suggest.menuId === target.menuId
  const running = mine && suggest.running
  const failed = mine && (suggest.status === 'FAILED' || suggest.status === 'CANCELED')
  return (
    <li className="flex flex-col gap-1.5 py-3">
      <div className="flex flex-wrap items-center gap-1.5">
        <strong className="text-label text-ink">{target.name}</strong>
        <Pill tone="gray">{categoryGroupText(target.category, target.costGroup)}</Pill>
        {target.reasons.map((reason) => <Pill key={reason} tone="amber">{IMPROVE_REASON_LABEL[reason] ?? reason}</Pill>)}
      </div>
      <p className="text-caption text-ink">원가율 <strong className="num">{rateText(target.costRate)}</strong> / 목표 <span className="num">{targetRateText(target.targetCostRate)}</span>{target.targetCostRateDefault ? ' (기본값)' : ''} · 원가 <span className="num">{won(Math.round(Number(target.cost)))}원</span> · 판매가 <span className="num">{won(Math.round(Number(target.price)))}원</span></p>
      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1.5">
        <p className="text-caption text-ink-sub">1개당 이익 {profitChangeLine(target, (value) => won(Math.round(Number(value))) + '원')}</p>
        <div className="ml-auto flex shrink-0 gap-1.5">
          {count > 0 && <button type="button" onClick={() => onOpen(target.menuId, null)} className={SMALL_SECONDARY}>받은 추천 {count}</button>}
          <button type="button" aria-busy={running || undefined} disabled={suggest.running} onClick={() => suggest.start(target.menuId)} className={SMALL_PRIMARY}>
            <Sparkles size={13} aria-hidden="true" />{running ? '추천 중…' : 'AI 개선 추천'}
          </button>
        </div>
      </div>
      {running && <div className="flex justify-center py-1"><AiThinking state="composing" showLabel label={RUNNING_TEXT[suggest.status] ?? '개선 방향을 정리하고 있어요…'} /></div>}
      {failed && <p role="alert" className="rounded-input bg-danger-bg p-3 text-caption text-danger">{improveFailureMessage(suggest.job?.errorCode)}</p>}
      {mine && suggest.error && <p role="alert" className="text-caption text-danger">{suggest.error.message}</p>}
    </li>
  )
}

/**
 * AI 메뉴 개선 추천 (UF-16 2 · 3단계, #138 · #185): 원가 · 이익이 나빠진 메뉴의 개선 방향 · 새 이름 · 참고 판매가.
 * 판매량 부진은 쿠폰 추천이 다루므로 여기서는 원가 쪽만 본다. 추천만 보여 주고 메뉴는 바꾸지 않는다 (수정은 메뉴 관리).
 */
export default function MenuImproveSection() {
  const candidates = useImproveCandidates()
  const suggest = useMenuImproveSuggest()
  const [open, setOpen] = useState(null)   // { menuId, suggestionId }
  const [shownId, setShownId] = useState(null)
  // 새 추천이 끝나면 그 메뉴의 추천을 한 번 열어 준다 (렌더 중에 맞춘다)
  if (suggest.suggestionId && suggest.suggestionId !== shownId) {
    setShownId(suggest.suggestionId)
    setOpen({ menuId: suggest.menuId, suggestionId: suggest.suggestionId })
  }
  const data = candidates.data
  const openName = data?.candidates.find((target) => target.menuId === open?.menuId)?.name

  return (
    <section aria-labelledby="menu-improve" className="flex flex-col gap-3">
      <div>
        <p className="mb-1 flex items-center gap-1.5 text-caption font-bold text-woori-blue"><Sparkles size={15} aria-hidden="true" />재료 단가 · 원가율 기반</p>
        <h2 id="menu-improve" className="text-h2 font-bold text-ink">AI 메뉴 개선 추천</h2>
        <p className="mt-2 text-label text-ink-sub">원가가 올라 이익이 줄었거나 원가율이 목표를 넘은 메뉴의 개선 방향을 추천받아요. 판매가 줄어든 메뉴는 혜택(쿠폰) 추천에서 다뤄요.</p>
      </div>
      <GroupCostRates />
      {candidates.isPending ? <SkeletonCard lines={3} />
        : candidates.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{candidates.error.message}</p><button type="button" onClick={() => candidates.refetch()} className={SECONDARY}>다시 불러오기</button></Card>
          : <>
            <p className="text-caption text-ink-sub">기준 {data.baseDate} · 28일 전({data.comparedDate})과 비교 · 1개당 이익이 {Number(data.profitDropRate)}% 이상 줄거나 원가율이 목표를 넘은 판매 중 메뉴</p>
            {data.candidates.length === 0
              ? <Card gap="gap-2" pad="p-5"><p className="text-body font-bold text-ink">개선이 필요한 메뉴가 없어요</p><p className="text-label text-ink-sub">판매 중인 메뉴의 원가율과 이익이 목표 안에 있어요.</p></Card>
              : <Card tone="line" gap="gap-0" pad="px-4"><ul className="divide-y divide-line">{data.candidates.map((target) => <Candidate key={target.menuId} target={target} suggest={suggest} onOpen={(menuId, suggestionId) => setOpen({ menuId, suggestionId })} />)}</ul></Card>}
            {data.excluded.length > 0 && <details className="rounded-input border border-line p-3 text-caption text-ink-sub">
              <summary className="min-h-11 cursor-pointer content-center font-bold text-ink">원가를 계산할 수 없는 메뉴 {data.excluded.length}개</summary>
              <ul className="mt-2 flex flex-col gap-1.5">{data.excluded.map((row) => <li key={row.menuId} className="flex flex-wrap items-center gap-2">
                <span className="text-ink">{row.name}</span><span>{IMPROVE_EXCLUDED_LABEL[row.reason] ?? row.reason}</span>
                <Link to={`/menu/${row.menuId}/edit`} className="font-bold text-woori-deep underline">레시피 · 단가 확인</Link>
              </li>)}</ul>
            </details>}
          </>}
      <p className="text-caption text-ink-sub">추천을 받거나 확인해도 메뉴 · 레시피 · 판매가는 바뀌지 않아요. 세트 구성 추천은 이후에 추가될 예정이에요.</p>

      <Sheet open={Boolean(open)} onOpenChange={(value) => { if (!value) setOpen(null) }} title={openName ? `메뉴 개선 추천: ${openName}` : 'AI 메뉴 개선 추천'} description="확인된 사실과 AI 제안을 나눠 보여 줘요. 메뉴 수정은 직접 해 주세요.">
        {open && <MenuImproveDetail key={`${open.menuId}:${open.suggestionId}`} menuId={open.menuId} initialSuggestionId={open.suggestionId} />}
      </Sheet>
    </section>
  )
}
