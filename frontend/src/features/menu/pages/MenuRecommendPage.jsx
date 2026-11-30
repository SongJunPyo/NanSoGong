import { useRef, useState } from 'react'
import { ChevronDown, ChevronRight, Coffee, Lightbulb, Sparkles, TrendingUp } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, H2, Pill } from '@/components/common/ui'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import AiThinking from '@/components/common/AiThinking'
import { Sheet } from '@/components/ui/sheet'
import { useMenuDemoAnalysis as useMenuAnalysis, useMenuDemoWorkspace as useMenuWorkspace, useMenuRecommendationAction } from '@/features/menu/queries'
import { demoPeriod } from '@/features/menu/mock'
import { RECOMMENDATION_KINDS, RECOMMENDATION_STATUSES, RECOMMENDATION_TONES, shortDate } from '@/features/menu/menuLogic'
import AiAnalysis from '@/components/common/AiAnalysis'
import { won } from '@/lib/format'
import MenuTabs from '@/features/menu/components/MenuTabs'
import MenuForm from '@/features/menu/components/DemoMenuForm'
import MenuRecommendationCard, { MenuSetForm } from '@/features/menu/components/MenuRecommendationCard'

// 추천받기를 누르면 팝업에서 보여 줄 분석 4단계 (AiAnalysis). 목업은 타이머로 진행하고, 끝나면 만든 추천안을 같은 팝업에 띄운다
const ANALYSIS_STEPS = {
  NEW: [
    { label: '판매 데이터 확인', detail: '최근 판매 수량 · 순위' },
    { label: '인기 · 부진 메뉴 찾기', detail: '직전 기간과 비교' },
    { label: '기존 재료로 만들 메뉴 고르기', detail: '재고 품목 · 레시피 확인' },
    { label: '원가 · 판매가 초안 계산', detail: '마진 · 운영 기간 정리' },
  ],
  SET: [
    { label: '판매 데이터 확인', detail: '최근 판매 수량 · 순위' },
    { label: '함께 주문된 메뉴 찾기', detail: '같은 주문에 담긴 메뉴 조합' },
    { label: '세트 구성 고르기', detail: '판매 중인 메뉴만' },
    { label: '세트 가격 · 할인 부담 계산', detail: '개별 가격 합계와 비교' },
  ],
  IMPROVE: [
    { label: '판매 데이터 확인', detail: '최근 판매 수량 · 순위' },
    { label: '판매가 줄어든 메뉴 찾기', detail: '직전 기간 대비 변화' },
    { label: '이름 · 레시피 점검', detail: '재료 사용량 · 안내 문구' },
    { label: '개선안 정리', detail: '바뀌는 점 · 변경 전후' },
  ],
}
const POPUP_TITLE = { NEW: 'AI 신메뉴 추천', SET: 'AI 세트 추천', IMPROVE: 'AI 메뉴 개선안' }

export default function MenuRecommendPage() {
  const workspaceQuery = useMenuWorkspace()
  const analysis = useMenuAnalysis({ ...demoPeriod, group: 'ALL', weather: 'ALL' })
  const [stage, setStage] = useState('')
  const [editing, setEditing] = useState(null)
  const [saving, setSaving] = useState(false)
  // 추천 팝업 — { kind, recId, analyzing, error }. analyzing: 4단계 분석 표시 중 · recId: 만든(또는 다시 본) 추천안
  const [popup, setPopup] = useState(null)
  const [undecidedOpen, setUndecidedOpen] = useState(false) // 결정하지 않은 추천 목록 펼침
  const generationLock = useRef(false)
  const generate = useMenuRecommendationAction(setStage)
  const workspace = workspaceQuery.data
  const best = analysis.data?.popular[0]
  const poor = analysis.data?.poor[0]
  // 추천안 검토에는 사장님이 결정한 추천안(승인 · 보류 · 반려 · 등록 완료)만 보여 준다. 결정 전 추천안은 팝업에서 본다
  const decided = workspace?.recommendations.filter((rec) => rec.status !== 'PENDING') ?? []
  const undecided = workspace?.recommendations.filter((rec) => rec.status === 'PENDING') ?? []
  const popupRec = popup?.recId ? workspace?.recommendations.find((rec) => rec.id === popup.recId) : null
  const create = async (kind) => {
    if (generationLock.current) return
    generationLock.current = true
    setPopup({ kind, recId: null, analyzing: true, error: '' })
    try {
      const response = await generate.mutateAsync(kind)
      setPopup((current) => current && { ...current, recId: response.result.id })
    } catch (err) {
      setPopup((current) => current && { ...current, error: err.message })
    } finally { generationLock.current = false }
  }
  const openRec = (rec) => setPopup({ kind: rec.kind, recId: rec.id, analyzing: false, error: '' })
  const closePopup = () => { if (!popup?.analyzing) setPopup(null) }
  const approve = (recommendation) => { setEditing(recommendation); setSaving(false) }
  const finish = () => setEditing(null)
  const busy = Boolean(popup?.analyzing) || generate.isPending || !analysis.data
  const loadingKind = popup?.analyzing ? popup.kind : null

  return (
    <Screen title="메뉴" back={false} tab wide compact>
      <MenuTabs />
      <div><p className="mb-1 flex items-center gap-1.5 text-caption font-bold text-woori-blue"><Sparkles size={15} aria-hidden="true" />판매 자료 기반 · 시연 추천</p><h2 className="text-h2 font-bold text-ink">AI 메뉴 추천</h2><p className="mt-2 text-label text-ink-sub">유지할 메뉴와 바꿀 메뉴를 살펴보고, 필요한 추천만 받아요.</p></div>
      <p className="rounded-input bg-woori-tint px-4 py-3 text-caption text-woori-deep">시연 모드 · {shortDate(demoPeriod.from)}–{shortDate(demoPeriod.to)} 판매 자료를 집계해 추천 초안을 만들어요. AI·네이버 검색 API는 연결되지 않았으며 실제 검색량은 조회하지 않아요.</p>
      {workspaceQuery.error || analysis.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{(workspaceQuery.error ?? analysis.error).message}</p><button type="button" onClick={() => { workspaceQuery.refetch(); analysis.refetch() }} className="min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-woori-deep">다시 불러오기</button></Card> : workspaceQuery.isPending || analysis.isPending ? <SkeletonCard lines={5} /> : <>
        <div className="grid items-stretch gap-4 xl:grid-cols-3">
          <Card gap="gap-3" pad="p-4 sm:p-5" className="xl:col-span-3"><div className="flex items-center justify-between gap-2"><H2><span className="flex items-center gap-2"><TrendingUp size={18} className="text-woori-blue" aria-hidden="true" />인기 메뉴 유지 추천</span></H2><Pill tone="deep">판매 상위</Pill></div>{best ? <><p className="text-label leading-relaxed text-ink"><strong>{best.menu.name}</strong>가 꾸준히 잘 팔리고 있어요. 현재 메뉴 구성을 유지해 보세요!</p><div className="flex flex-wrap gap-2"><Pill>{best.rank}위</Pill><Pill>{won(best.quantity)}개 판매</Pill><Pill tone="gray">최근 {best.change === null ? '비교 자료 부족' : (best.change >= 0 ? '+' : '') + best.change.toFixed(1) + '%'}</Pill></div><p className="text-caption text-ink-sub">근거: 같은 기간의 판매 수량·순위·직전 기간 대비 변화</p></> : <p className="text-label text-ink-sub">유지 추천을 판단할 판매 자료가 부족합니다.</p>}</Card>
          <Card tone="line" gap="gap-4" pad="p-5"><H2><span className="flex items-center gap-2"><Lightbulb size={18} className="text-woori-blue" aria-hidden="true" />부진 분석 · 신메뉴 제안</span></H2><p className="text-label leading-relaxed text-ink">{poor ? poor.menu.name + ' 판매가 직전 기간보다 ' + Math.abs(poor.change).toFixed(1) + '% 감소했어요. 기존 재료를 활용한 새 구성을 검토해 보세요.' : '메뉴별 판매와 기존 재료를 바탕으로 새로운 구성을 검토해 보세요.'}</p><p className="text-caption text-ink-sub">시즌 외 메뉴나 출시 직후 메뉴를 부진으로 단정하지 않아요.</p><ButtonLoading variant="secondary" className="mt-auto" loading={loadingKind === 'NEW'} disabled={busy && loadingKind !== 'NEW'} loadingText="AI가 분석 중..." onClick={() => create('NEW')}>AI 신메뉴 추천받기</ButtonLoading></Card>
          <Card tone="line" gap="gap-4" pad="p-5"><H2><span className="flex items-center gap-2"><Coffee size={18} className="text-woori-blue" aria-hidden="true" />세트 메뉴 제안</span></H2><p className="text-label leading-relaxed text-ink">함께 주문된 시연 이력이 있는 인기 음료와 디저트로 세트를 구성해 보세요.</p><p className="text-caption text-ink-sub">구성·세트 가격·할인 부담을 확인한 뒤 저장할 수 있어요.</p><ButtonLoading variant="secondary" className="mt-auto" loading={loadingKind === 'SET'} disabled={busy && loadingKind !== 'SET'} loadingText="AI가 분석 중..." onClick={() => create('SET')}>AI 세트 추천받기</ButtonLoading></Card>
          <Card tone="line" gap="gap-4" pad="p-5"><H2><span className="flex items-center gap-2"><Sparkles size={18} className="text-woori-blue" aria-hidden="true" />기존 메뉴 개선 제안</span></H2><p className="text-label leading-relaxed text-ink">{poor ? poor.menu.name + '의 이름·레시피를 점검하고 변경 전후를 확인해 보세요.' : '현재는 비교 자료가 충분한 판매 감소 메뉴가 없어요.'}</p><p className="text-caption text-ink-sub">개선안 승인만으로 가격·레시피·판매 상태가 바뀌지는 않아요.</p><ButtonLoading variant="secondary" className="mt-auto" loading={loadingKind === 'IMPROVE'} disabled={!poor || busy && loadingKind !== 'IMPROVE'} loadingText="AI가 분석 중..." onClick={() => create('IMPROVE')}>AI 메뉴 개선안 받기</ButtonLoading></Card>
        </div>
        <section aria-labelledby="menu-rec-review" className="flex flex-col gap-3">
          <div><h2 id="menu-rec-review" className="text-h2 font-bold text-ink">추천안 검토</h2><p className="mt-1 text-label text-ink-sub">승인 · 보류한 추천안이 여기에 모여요. 누르면 다시 볼 수 있어요.</p></div>
          {decided.length === 0 ? (
            <Card gap="gap-2" pad="p-5"><p className="flex items-center gap-2 text-body font-bold text-ink"><Sparkles size={18} className="text-woori-blue" aria-hidden="true" />AI 추천을 통해 메뉴를 개선해 보세요!</p><p className="text-label text-ink-sub">위의 추천받기 버튼을 누르면 AI가 판매 자료를 분석해서 추천안을 보여 드려요.</p></Card>
          ) : (
            <Card tone="line" gap="gap-0" pad="px-4"><ul className="divide-y divide-line">{decided.map((rec) => (
              <li key={rec.id}><button type="button" onClick={() => openRec(rec)} className="flex min-h-14 w-full min-w-0 items-center gap-2 py-2 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">
                <Pill tone={RECOMMENDATION_TONES[rec.status]}>{RECOMMENDATION_STATUSES[rec.status]}</Pill>
                <span className="min-w-0 flex-1 truncate text-label text-ink"><span className="text-ink-sub">{RECOMMENDATION_KINDS[rec.kind]} · </span><strong>{rec.name}</strong></span>
                <ChevronRight size={16} className="shrink-0 text-ink-sub" aria-hidden="true" />
              </button></li>
            ))}</ul></Card>
          )}
          {/* 결정하지 않은 추천 — 펼쳐서 원하는 추천을 골라 연다 (추천 목록은 최근 것이 앞) */}
          {undecided.length > 0 && <div className="flex flex-col gap-2">
            <button type="button" aria-expanded={undecidedOpen} aria-controls="menu-rec-undecided" onClick={() => setUndecidedOpen(!undecidedOpen)} className="inline-flex min-h-11 items-center gap-1 self-start rounded-lg px-1 text-label font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue">아직 결정하지 않은 추천 {undecided.length}개<ChevronDown size={16} aria-hidden="true" className={`motion-safe:transition-transform ${undecidedOpen ? 'rotate-180' : ''}`} /></button>
            {undecidedOpen && <Card tone="line" gap="gap-0" pad="px-4"><ul id="menu-rec-undecided" className="divide-y divide-line">{undecided.map((rec) => (
              <li key={rec.id}><button type="button" onClick={() => openRec(rec)} className="flex min-h-14 w-full min-w-0 items-center gap-2 py-2 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">
                <Pill tone={RECOMMENDATION_TONES[rec.status]}>{RECOMMENDATION_STATUSES[rec.status]}</Pill>
                <span className="min-w-0 flex-1 truncate text-label text-ink"><span className="text-ink-sub">{RECOMMENDATION_KINDS[rec.kind]} · </span><strong>{rec.name}</strong></span>
                <ChevronRight size={16} className="shrink-0 text-ink-sub" aria-hidden="true" />
              </button></li>
            ))}</ul></Card>}
          </div>}
        </section>
      </>}
      <Sheet open={Boolean(popup)} onOpenChange={(open) => { if (!open) closePopup() }} title={popup ? POPUP_TITLE[popup.kind] : ''} description="시연 판매 자료로 만든 추천안이에요. 승인 · 보류 · 반려를 골라 주세요.">
        {popup && (popup.analyzing
          ? <AiAnalysis title="AI가 분석하고 있어요" state="solving" steps={ANALYSIS_STEPS[popup.kind]} onDone={() => setPopup((current) => current && { ...current, analyzing: false })} />
          : popup.error
            ? <Card tone="warn"><p role="alert" className="text-label text-danger">{popup.error}</p><button type="button" onClick={() => setPopup(null)} className="min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-woori-deep">닫기</button></Card>
            : popupRec
              ? <div className="pb-4"><MenuRecommendationCard recommendation={popupRec} onApproved={(rec) => { setPopup(null); approve(rec) }} /></div>
              : <div className="flex justify-center py-10"><AiThinking state="composing" showLabel label={stage || '추천안을 정리하고 있어요'} /></div>)}
      </Sheet>
      <Sheet open={Boolean(editing)} onOpenChange={(open) => { if (!open && !saving) setEditing(null) }} title={editing?.kind === 'SET' ? '승인한 세트 구성 수정' : '승인한 추천 상세 수정'} description="승인한 초안을 검토하는 단계예요. 최종 저장 전에는 메뉴가 변경되지 않아요.">
        {editing && workspace && (editing.kind === 'SET' ? <MenuSetForm key={editing.id} recommendation={editing} onSaved={finish} onCancel={() => setEditing(null)} onBusyChange={setSaving} /> : <MenuForm key={editing.id} initial={editing.draft} recommendationId={editing.id} submitLabel={editing.kind === 'NEW' ? '메뉴 추가하기' : '변경 내용 저장'} onSaved={finish} onCancel={() => setEditing(null)} onBusyChange={setSaving} />)}
      </Sheet>
    </Screen>
  )
}
