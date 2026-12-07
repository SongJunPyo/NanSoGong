import { useState } from 'react'
import { ArrowLeft, ChevronRight, Sparkles } from 'lucide-react'
import { ButtonLoading } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import AiThinking from '@/components/common/AiThinking'
import { useImproveCandidates, useMenuImproveReview, useMenuActions, useMenuSetting } from '@/features/menu/queries'
import {
  COST_GROUPS, IMPROVE_EXCLUDED_LABEL, groupCostRatesError, groupCostRatesForm, targetRateText, toGroupCostRates,
} from '@/features/menu/menuModel'
import MenuImproveDetail from './MenuImproveDetail'
import { menuImproveFailed } from '../menuImproveReviewModel'

const SECONDARY = 'min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-ink hover:bg-surface-muted disabled:opacity-50'
/** 그룹별 목표 원가율 (우유 없는 음료 · 우유 든 음료 · 디저트). 빈칸은 매장 기본 원가율을 쓴다 */
function GroupCostRates() {
  const setting = useMenuSetting()
  const action = useMenuActions()
  const [form, setForm] = useState(null)
  const [error, setError] = useState('')
  if (setting.error) return <p role="alert" className="text-caption text-danger">{setting.error.message}</p>
  if (!setting.data) return <p role="status" className="py-2 text-caption text-ink-sub">설정을 불러오고 있어요…</p>
  const base = targetRateText(setting.data.targetCostRate)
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
    <div className="space-y-3 pt-2 text-caption text-ink-sub">
      <div className="flex items-center justify-between gap-2">
        <p>공통 기본값 <strong className="num ml-1 font-semibold text-ink">{base}</strong></p>
        {form === null && <button type="button" onClick={() => setForm(groupCostRatesForm(setting.data))} className="min-h-8 rounded-lg px-2 font-bold text-woori-deep hover:bg-white">변경</button>}
      </div>
      {form === null
        ? <dl className="divide-y divide-line rounded-input bg-white px-3">
          {COST_GROUPS.map(({ key, label }) => <div key={key} className="flex min-h-11 items-center justify-between gap-3"><dt>{label}</dt><dd className="flex shrink-0 items-center gap-2">{setting.data[key] == null && <span className="text-[10px] text-ink-mute">기본</span>}<strong className="num text-label font-semibold text-ink">{targetRateText(setting.data[key] ?? setting.data.targetCostRate)}</strong></dd></div>)}
        </dl>
        : <>
          <div className="space-y-2">
            {COST_GROUPS.map(({ key, label }) => <label key={key} className="flex min-h-11 items-center justify-between gap-3"><span>{label}</span>
              <span className="relative w-24 shrink-0"><input aria-label={`${label} 목표 원가율`} type="number" inputMode="decimal" step="0.01" min="0.01" max="100" value={form[key]} placeholder={String(Number(setting.data.targetCostRate))} disabled={action.isPending} onChange={(event) => setForm((current) => ({ ...current, [key]: event.target.value }))} className="num h-10 w-full rounded-lg border border-line bg-white pl-3 pr-7 text-right text-label text-ink focus-visible:outline-2 focus-visible:outline-woori-blue" /><span aria-hidden="true" className="pointer-events-none absolute top-1/2 right-3 -translate-y-1/2">%</span></span>
            </label>)}
          </div>
          <p className="text-[11px]">비워두면 공통 기본값 {base}를 적용해요.</p>
          <div className="flex justify-end gap-2">
            <button type="button" disabled={action.isPending} onClick={() => { setForm(null); setError('') }} className={SECONDARY}>취소</button>
            <ButtonLoading full={false} className="min-h-11 text-caption" loading={action.isPending} loadingText="저장 중..." onClick={save}>저장</ButtonLoading>
          </div>
        </>}
      {error && <p role="alert" className="text-danger">{error}</p>}
    </div>
  )
}

/** 메뉴별 실제 후보와 받은 추천만 표시하고, 없는 추천은 명시적으로 시작한다. */
export default function MenuImproveSection() {
  const candidates = useImproveCandidates()
  const [open, setOpen] = useState(false)
  // 팝업이 열려 있으면 결과를 바로 보여 주므로 AI 도우미가 따로 알리지 않는다 (#585)
  const review = useMenuImproveReview({ open })
  const [picked, setPicked] = useState(null)
  const targets = candidates.data?.candidates ?? []
  const missingIds = targets.filter((target) => !review.results.some((entry) => entry.menuId === target.menuId)).map((target) => target.menuId)
  const failedIds = targets.filter((target) => menuImproveFailed(review.results.find((entry) => entry.menuId === target.menuId))).map((target) => target.menuId)
  const overTarget = targets.filter((target) => target.reasons.includes('COST_RATE_OVER_TARGET')).length
  const show = () => {
    setPicked(null)
    setOpen(true)
    review.start(missingIds)
  }
  const label = candidates.isPending ? '메뉴 원가를 확인하고 있어요.' : candidates.error ? '메뉴 원가를 다시 확인해 주세요.' : overTarget ? `목표 원가율보다 높은 메뉴가 ${overTarget}개 있어요.` : targets.length ? `이익 변화를 확인할 메뉴가 ${targets.length}개 있어요.` : candidates.data?.excluded.length ? `원가 확인이 필요한 메뉴가 ${candidates.data.excluded.length}개 있어요.` : '현재 개선이 필요한 메뉴가 없어요.'
  return <section aria-label="AI 메뉴 개선 추천" className="flex min-w-0 flex-col gap-3">
    <div id="menu-improve" className="assistant-guidance-area flex min-w-0 items-center justify-between gap-2 rounded-card bg-woori-tint p-4">
      <p className="min-w-0 text-[13px] font-semibold leading-relaxed text-ink">{label}</p>
      <button type="button" onClick={show} aria-haspopup="dialog" disabled={candidates.isPending || Boolean(candidates.error)} className="inline-flex min-h-8 shrink-0 items-center gap-1 rounded-lg bg-white px-2 text-[11px] font-bold text-woori-deep shadow-sm hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-40"><Sparkles size={14} aria-hidden="true" />AI 메뉴 개선</button>
    </div>
    {candidates.error && <p role="alert" className="text-caption text-danger">{candidates.error.message}<button type="button" className="ml-2 underline" onClick={() => candidates.refetch()}>다시 조회</button></p>}
    <Sheet open={open} onOpenChange={setOpen} title="AI 메뉴 개선 추천">
      {picked ? <div className="space-y-4"><button type="button" onClick={() => setPicked(null)} className="inline-flex min-h-8 items-center gap-1 text-caption font-bold text-woori-deep"><ArrowLeft size={15} />메뉴 목록</button><h3 className="text-h2 font-bold text-ink">{picked.name}</h3><MenuImproveDetail key={picked.menuId} menuId={picked.menuId} initialSuggestionId={picked.suggestionId} /></div> : <div className="space-y-4 pb-3">
        {review.preparing && !review.results.length ? <div role="status" className="flex min-h-52 items-center justify-center"><AiThinking size={64} showLabel label="메뉴 원가와 개선 제안을 확인하고 있어요." /></div> : <>
          {review.running && <div role="status" className="flex justify-center py-3"><AiThinking size={48} showLabel label="AI가 메뉴별 개선 방향을 정리하고 있어요." /></div>}
          <ul className="divide-y divide-line">{targets.map((target) => {
            const result = review.results.find((entry) => entry.menuId === target.menuId)
            const failed = menuImproveFailed(result)
            const preparing = review.requestedMenuIds.includes(target.menuId)
            return <li key={target.menuId} className="py-3"><div className="flex min-w-0 items-center justify-between gap-2"><strong className="min-w-0 text-label text-ink">{target.name}</strong>{result?.suggestionId ? <button type="button" onClick={() => setPicked({ ...target, suggestionId: result.suggestionId })} className="inline-flex min-h-8 shrink-0 items-center gap-1 text-caption font-bold text-woori-deep">자세히<ChevronRight size={15} aria-hidden="true" /></button> : !result && !preparing ? <button type="button" aria-label={`${target.name} 분석하기`} disabled={review.running} onClick={() => review.start([target.menuId])} className="min-h-8 shrink-0 text-caption font-bold text-woori-deep disabled:opacity-40">분석하기</button> : <span className="text-[11px] text-ink-sub">{failed ? '확인 필요' : '분석 중…'}</span>}</div>{failed && <p role="alert" className="mt-1 text-caption text-danger">{result?.error?.message ?? '추천을 만들지 못했어요.'}</p>}</li>
          })}</ul>
          {!targets.length && <p className="py-4 text-caption text-ink-sub">{candidates.data?.excluded.length ? '추천할 수 있는 메뉴가 없어요. 아래의 원가 확인 항목을 먼저 확인해 주세요.' : '현재 원가율·이익 기준으로 개선할 메뉴가 없어요.'}</p>}
          {failedIds.length > 0 && <button type="button" disabled={review.running} onClick={() => review.start(failedIds)} className={SECONDARY}>실패한 추천 다시 확인</button>}
        </>}
        <details className="rounded-xl bg-surface-muted p-3"><summary className="min-h-8 cursor-pointer text-caption font-bold text-ink-sub">목표 원가율 설정</summary><GroupCostRates /></details>
        {candidates.data?.excluded.length > 0 && <details className="rounded-xl border border-line p-3 text-caption"><summary className="min-h-8 cursor-pointer font-bold text-ink-sub">원가 확인이 필요한 메뉴 {candidates.data.excluded.length}개</summary><ul className="space-y-2 pt-2">{candidates.data.excluded.map((row) => <li key={row.menuId} className="flex justify-between gap-2"><span>{row.name}</span><span className="text-ink-sub">{IMPROVE_EXCLUDED_LABEL[row.reason] ?? row.reason}</span></li>)}</ul></details>}
      </div>}
    </Sheet>
  </section>
}
