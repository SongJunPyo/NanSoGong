import { useRef, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { ArrowLeft, ArrowRight, CheckCircle2, Send } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { useMyStores } from '@/hooks/useAuthSession'
import { useMenus } from '@/features/menu/queries'
import { useCouponReadScope } from '../queries'
import { useCouponPreviews } from '../useCouponPreviews'
import { newId } from '@/utils/id'
import { todayDateKey } from '@/utils/format'
import { COUPON_PREVIEW_NOTICE, initialCouponDraft, couponDraftErrors, couponExpiry, couponPreviewEditable, couponSendErrors, createCouponPreview, couponDraftFromCondition, couponConditionFromDraft } from '../couponComposerModel'
import CouponSuggestionComposer from '../components/CouponSuggestionComposer'
import CouponRevisionComposer from '../components/CouponRevisionComposer'
import CouponPreview from '../components/CouponPreview'
import { EditForm } from './PromotionEditPage'
import { periodText, scheduleText } from '../promotionModel'
import CouponSendFields from '../components/CouponSendFields'
import BenefitsTabs from '../components/BenefitsTabs'

const PRIMARY = 'inline-flex min-h-12 cursor-pointer items-center justify-center gap-2 rounded-input bg-woori-deep px-6 text-label font-bold text-white hover:bg-woori-blue focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40'

export default function CouponCreatePage() {
  const scope = useCouponReadScope()
  const [params] = useSearchParams()
  const suggestionId = params.get('suggestionId')
  const previewId = params.get('previewId')
  const couponId = params.get('couponId')
  return <Screen title="쿠폰" back={false} tab wide>
    <BenefitsTabs />
    {scope.memberId && scope.storeId ? <CouponCreation key={`${scope.memberId}:${scope.sessionEpoch}:${scope.storeId}:${suggestionId ?? previewId ?? couponId ?? 'new'}`} suggestionId={suggestionId} previewId={previewId} couponId={couponId} /> : <p className="rounded-card bg-surface-muted p-5 text-label text-ink-sub">로그인하고 매장을 선택해 주세요.</p>}
  </Screen>
}

function CouponCreation({ suggestionId, previewId, couponId }) {
  const { records } = useCouponPreviews()
  if (couponId) return <CouponRevisionComposer id={couponId} />
  if (suggestionId) return <CouponSuggestionComposer id={suggestionId} />
  const record = records.find((item) => item.id === previewId)
  if (previewId && !couponPreviewEditable(record)) return <div className="space-y-3"><p className="text-label text-ink-sub">수정할 수 있는 시연 쿠폰이 없어요. 새로고침으로 기록이 지워졌거나 기간이 끝났을 수 있어요.</p><Link to="/benefits/performance" className="font-bold text-woori-deep underline">쿠폰 관리로 돌아가기</Link></div>
  return <CouponComposer record={record} />
}

export function CouponComposer({ record } = {}) {
  const navigate = useNavigate()
  const scope = useCouponReadScope()
  const stores = useMyStores()
  const menus = useMenus()
  const previews = useCouponPreviews()
  const [draft, setDraft] = useState(() => record ? { ...record.draft, menuIds: [...record.draft.menuIds] } : initialCouponDraft())
  const [send, setSend] = useState(() => record?.send ?? { audience: 'ALL', audienceNote: '', schedule: 'NOW', sendAt: `${todayDateKey()}T10:00` })
  const [step, setStep] = useState(1)
  const [errors, setErrors] = useState({})
  const [result, setResult] = useState(null)
  const heading = useRef(null)
  const submissionId = useRef(null)
  const storeName = stores.data?.find((store) => store.storeId === scope.storeId)?.name ?? '우리 매장'
  const options = (menus.data ?? []).filter((menu) => menu.menuType === 'MENU' && !menu.deletedAt && menu.saleStatus !== 'INACTIVE')
  const names = options.filter((menu) => draft.menuIds.includes(menu.id)).map((menu) => menu.name)
  const changeSend = (key, value) => { setSend((current) => ({ ...current, [key]: value })); setErrors({}) }
  const focusHeading = () => requestAnimationFrame(() => heading.current?.focus())
  const move = (next) => { setStep(next); setErrors({}); focusHeading() }
  const submit = (event, nextDraft = draft) => {
    event?.preventDefault()
    if (step === 1) {
      const issues = couponDraftErrors(nextDraft)
      if (nextDraft.scope === 'MENU' && (menus.isError || nextDraft.menuIds.some((id) => !options.some((menu) => menu.id === id)))) issues.menuIds = '판매 중인 상품을 다시 확인해 주세요.'
      if (Object.keys(issues).length) { setErrors(issues); focusHeading(); return }
      if (record) {
        try { setResult(previews.update(record.id, { draft: nextDraft, menuNames: options.filter((menu) => nextDraft.menuIds.includes(menu.id)).map((menu) => menu.name) })); focusHeading() }
        catch (error) { setErrors({ submit: error.message }); focusHeading() }
        return
      }
      move(2)
      return
    }
    const issues = couponSendErrors(send)
    if (Object.keys(issues).length) { setErrors(issues); focusHeading(); return }
    if (submissionId.current) return
    submissionId.current = newId()
    try {
      const record = createCouponPreview({ id: submissionId.current, draft, send, menuNames: names, storeName })
      previews.save(record)
      setResult(record)
      focusHeading()
    } catch (error) { submissionId.current = null; setErrors({ submit: error.message }) }
  }
  const validFrom = draft.condition?.validFrom ?? record?.validFrom ?? (send.schedule === 'LATER' && send.sendAt ? send.sendAt.slice(0, 10) : todayDateKey())

  if (result) return <section className="mx-auto flex w-full max-w-xl flex-col items-center gap-5 py-8 text-center">
    <CheckCircle2 size={60} className="text-woori-blue" aria-hidden="true" />
    <span className="rounded-chip bg-woori-tint px-3 py-1 text-caption font-bold text-woori-deep">화면 시연</span>
    <h2 ref={heading} tabIndex={-1} className="text-h1 font-bold text-ink outline-none">{record ? '쿠폰을 수정했어요!' : send.schedule === 'LATER' ? '발송 예약을 완료했습니다!' : '발송을 완료했습니다!'}</h2>
    <p className="text-label text-ink-sub">쿠폰 관리에서 방금 만든 쿠폰을 확인해 보세요.<br /><span className="text-caption">실제 고객 발송과 POS 등록은 하지 않았어요.</span></p>
    <div className="w-full text-left"><CouponPreview draft={draft} storeName={storeName} menuNames={names} validTo={result.validTo} /></div>
    <Link to="/benefits/performance" state={{ createdPreviewId: result.id }} className={`${PRIMARY} w-full`}>쿠폰 관리에서 확인<ArrowRight size={18} aria-hidden="true" /></Link>
  </section>

  return <>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <h2 ref={heading} tabIndex={-1} className="flex items-center gap-2 text-h1 font-bold text-ink outline-none"><button type="button" aria-label={record ? '쿠폰 관리로 돌아가기' : step === 1 ? '쿠폰 생성으로 돌아가기' : '쿠폰 내용 수정하기'} onClick={() => step === 2 ? move(1) : navigate(record ? '/benefits/performance' : '/benefits')} className="grid size-11 cursor-pointer place-items-center rounded-lg text-ink-sub hover:bg-surface-muted"><ArrowLeft size={23} /></button>{record ? '쿠폰 수정' : `STEP ${step}. ${step === 1 ? '쿠폰 만들기' : '쿠폰 보내기'}`}</h2>
      {!record && <ol aria-label="쿠폰 등록 단계" className="flex items-center gap-2 text-caption"><li aria-current={step === 1 ? 'step' : undefined} className={step === 1 ? 'font-bold text-woori-deep' : 'text-ink-sub'}>1. 내용 작성</li><ArrowRight size={14} aria-hidden="true" /><li aria-current={step === 2 ? 'step' : undefined} className={step === 2 ? 'font-bold text-woori-deep' : 'text-ink-sub'}>2. 발송 설정</li></ol>}
    </div>
    <p className="rounded-input bg-woori-tint px-4 py-3 text-caption text-ink-sub">{COUPON_PREVIEW_NOTICE}</p>
    {Object.keys(errors).length > 0 && <p role="alert" className="rounded-input bg-warning-bg px-4 py-3 text-caption text-danger">{Object.values(errors)[0]}</p>}
    {step === 1 ? <EditForm key={record?.id ?? 'manual-new'} suggestion={{ payload: couponConditionFromDraft(draft, record?.validFrom, record?.validTo) }} edit={{ isPending: false }} manual fixedFrom={record?.validFrom} onCancel={() => navigate(record ? '/benefits/performance' : '/benefits')} onManualSubmit={(condition) => { const next = couponDraftFromCondition(condition, draft); setDraft(next); submit(null, next) }} /> : <form noValidate onSubmit={submit} className="space-y-5">
      <section className="space-y-3 rounded-card bg-surface-muted p-4"><h3 className="text-label font-bold text-ink">{draft.title}</h3><p className="text-caption text-ink-sub">{periodText(draft.condition)} · {scheduleText(draft.condition)}</p><CouponPreview draft={draft} storeName={storeName} menuNames={names} validTo={draft.condition?.validTo ?? couponExpiry(validFrom, draft.validDays)} /></section>
      <CouponSendFields send={send} change={changeSend} errors={errors} />
      {errors.submit && <p role="alert" className="text-caption text-danger">{errors.submit}</p>}
      <div className="flex items-center gap-2"><button type="button" onClick={() => move(1)} className="min-h-10 rounded-input px-3 text-caption font-bold text-ink-sub">이전</button><button type="submit" className={`${PRIMARY} flex-1`}>발송 확인<Send size={16} aria-hidden="true" /></button></div>
    </form>}

  </>
}
