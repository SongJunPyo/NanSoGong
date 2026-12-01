import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, Sparkles } from 'lucide-react'
import { Card, Pill } from '@/components/common/ui'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { useImproveCandidates, useImproveSuggestions, useMenuActions, useMenuSetting } from '@/features/menu/queries'
import {
  COST_GROUPS, IMPROVE_EXCLUDED_LABEL, IMPROVE_REASON_LABEL, categoryGroupText, groupCostRatesError, improveEmptyMessage, groupCostRatesForm, profitChangeLine, rateText, targetRateText, toGroupCostRates,
} from '@/features/menu/menuModel'
import MenuImproveDetail from './MenuImproveDetail'

const SECONDARY = 'min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-ink hover:bg-surface-muted disabled:opacity-50'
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
 * 후보 한 줄: 확인된 사실(원가율 · 이익 변화 · 이유). 추천은 서버가 자동으로 만들고 화면에서 요청하지 않는다.
 * 받은 추천이 있는 메뉴만 눌러서 추천 창을 연다. 없는 메뉴는 문구 · 버튼 없이 사실만 보여 준다.
 */
function Candidate({ target, onOpen }) {
  const received = useImproveSuggestions(target.menuId)
  const count = received.data?.length ?? 0   // 불러오지 못하면 0 으로 보이지 않게 아래에서 오류를 따로 보여 준다
  const facts = (
    <span className="flex min-w-0 flex-1 flex-col gap-1.5">
      <span className="flex flex-wrap items-center gap-1.5">
        <strong className="text-label text-ink">{target.name}</strong>
        <Pill tone="gray">{categoryGroupText(target.category, target.costGroup)}</Pill>
        {target.reasons.map((reason) => <Pill key={reason} tone="amber">{IMPROVE_REASON_LABEL[reason] ?? reason}</Pill>)}
        {count > 0 && <Pill tone="blue">AI 추천 {count}</Pill>}
      </span>
      <span className="text-caption text-ink">원가율 <strong className="num">{rateText(target.costRate)}</strong> / 목표 <span className="num">{targetRateText(target.targetCostRate)}</span>{target.targetCostRateDefault ? ' (기본값)' : ''} · 원가 <span className="num">{won(Math.round(Number(target.cost)))}원</span> · 판매가 <span className="num">{won(Math.round(Number(target.price)))}원</span></span>
      <span className="text-caption text-ink-sub">1개당 이익 {profitChangeLine(target, (value) => won(Math.round(Number(value))) + '원')}</span>
      {received.isError && <span role="alert" className="flex flex-wrap items-center gap-x-2 text-caption text-danger">AI 추천을 불러오지 못했어요.{received.error?.message ? ' ' + received.error.message : ''}</span>}
    </span>
  )
  return (
    <li>
      {count > 0
        ? <button type="button" onClick={() => onOpen(target.menuId)} className="flex w-full min-w-0 items-center gap-2 py-3 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">{facts}<ChevronRight size={16} className="shrink-0 text-ink-sub" aria-hidden="true" /></button>
        : <div className="flex min-w-0 flex-col gap-1.5 py-3">{facts}
          {received.isError && <button type="button" onClick={() => received.refetch()} className="min-h-11 self-start px-1 text-caption font-bold text-woori-deep underline">다시 불러오기</button>}
        </div>}
    </li>
  )
}

/**
 * AI 메뉴 개선 추천 (UF-16 2 · 3단계, #138 · #185): 원가 · 이익이 나빠진 메뉴의 개선 방향 · 새 이름 · 참고 판매가.
 * 판매량 부진은 쿠폰 추천이 다루므로 여기서는 원가 쪽만 본다. 추천만 보여 주고 메뉴는 바꾸지 않는다 (수정은 메뉴 관리).
 */
export default function MenuImproveSection() {
  const candidates = useImproveCandidates()
  const [open, setOpen] = useState(null)   // { menuId, suggestionId }
  const data = candidates.data
  const openName = data?.candidates.find((target) => target.menuId === open?.menuId)?.name

  return (
    <section aria-labelledby="menu-improve" className="flex flex-col gap-3">
      <div>
        <p className="mb-1 flex items-center gap-1.5 text-caption font-bold text-woori-blue"><Sparkles size={15} aria-hidden="true" />재료 단가 · 원가율 기반</p>
        <h2 id="menu-improve" className="text-h2 font-bold text-ink">AI 메뉴 개선 추천</h2>
        <p className="mt-2 text-label text-ink-sub">원가가 올라 이익이 줄었거나 원가율이 목표를 넘은 메뉴를 보여 주고, AI가 개선 방향을 정리해 두면 눌러서 볼 수 있어요. 판매가 줄어든 메뉴는 혜택(쿠폰) 추천에서 다뤄요.</p>
      </div>
      <GroupCostRates />
      {candidates.isPending ? <SkeletonCard lines={3} />
        : candidates.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{candidates.error.message}</p><button type="button" onClick={() => candidates.refetch()} className={SECONDARY}>다시 불러오기</button></Card>
          : <>
            <p className="text-caption text-ink-sub">기준 {data.baseDate} · 28일 전({data.comparedDate})과 비교 · 1개당 이익이 {Number(data.profitDropRate)}% 이상 줄거나 원가율이 목표를 넘은 판매 중 메뉴</p>
            {data.candidates.length === 0
              ? <Card gap="gap-2" pad="p-5"><p className="text-body font-bold text-ink">{improveEmptyMessage(data.excluded.length).title}</p><p className="text-label text-ink-sub">{improveEmptyMessage(data.excluded.length).body}</p></Card>
              : <Card tone="line" gap="gap-0" pad="px-4"><ul className="divide-y divide-line">{data.candidates.map((target) => <Candidate key={target.menuId} target={target} onOpen={(menuId) => setOpen({ menuId, suggestionId: null })} />)}</ul></Card>}
            {data.excluded.length > 0 && <details className="rounded-input border border-line p-3 text-caption text-ink-sub">
              <summary className="min-h-11 cursor-pointer content-center font-bold text-ink">원가를 계산할 수 없는 메뉴 {data.excluded.length}개</summary>
              <ul className="mt-2 flex flex-col gap-1.5">{data.excluded.map((row) => <li key={row.menuId} className="flex flex-wrap items-center gap-2">
                <span className="text-ink">{row.name}</span><span>{IMPROVE_EXCLUDED_LABEL[row.reason] ?? row.reason}</span>
                <Link to={`/menu/${row.menuId}/edit`} className="font-bold text-woori-deep underline">레시피 · 단가 확인</Link>
              </li>)}</ul>
            </details>}
          </>}
      <p className="text-caption text-ink-sub">추천을 확인해도 메뉴 · 레시피 · 판매가는 바뀌지 않아요. 세트 구성 추천은 이후에 추가될 예정이에요.</p>

      <Sheet open={Boolean(open)} onOpenChange={(value) => { if (!value) setOpen(null) }} title={openName ? `메뉴 개선 추천: ${openName}` : 'AI 메뉴 개선 추천'} description="확인된 사실과 AI 제안을 나눠 보여 줘요. 메뉴 수정은 직접 해 주세요.">
        {open && <MenuImproveDetail key={`${open.menuId}:${open.suggestionId}`} menuId={open.menuId} initialSuggestionId={open.suggestionId} />}
      </Sheet>
    </section>
  )
}
