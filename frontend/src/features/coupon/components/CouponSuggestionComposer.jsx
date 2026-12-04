import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { useCouponEdit, useCouponSuggestion } from '../queries'
import { canEdit } from '../promotionEditModel'
import { SUGGESTION_STATUS_LABEL } from '../promotionModel'
import { EditForm } from '../pages/PromotionEditPage'
import { PromotionApprove } from '../pages/PromotionApprovePage'

/** AI 추천은 기존 검증·승인 API를 사용하는 생성 흐름이며, 직접 등록 시연과 분리한다. */
export default function CouponSuggestionComposer({ id }) {
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const query = useCouponSuggestion(id)
  const confirming = params.get('step') === 'confirm'
  const edit = useCouponEdit(id, { onSaved: (saved) => navigate(`/benefits/create?suggestionId=${saved.suggestionId}&step=confirm`, { replace: true }) })
  const next = () => setParams({ suggestionId: id, step: 'confirm' })
  const back = () => setParams({ suggestionId: id })
  if (query.isError) return <div className="space-y-3"><p role="alert" className="text-caption text-danger">{query.error.message}</p><button type="button" onClick={() => query.refetch()} className="min-h-11 text-caption font-bold text-woori-deep">다시 불러오기</button></div>
  const suggestion = query.data
  if (!suggestion) return <p role="status" className="py-6 text-caption text-ink-sub">추천을 불러오고 있어요.</p>
  if (confirming) return <div className="flex flex-col gap-4"><button type="button" onClick={back} className="min-h-11 self-start text-caption font-bold text-woori-deep">← 조건 다시 확인</button><h2 className="text-h1 font-bold text-ink">STEP 2. 최종 확인</h2><PromotionApprove key={id} id={id} creation /></div>
  if (edit.isSuccess) return <p role="status" className="text-caption text-ink-sub">확인 화면으로 이동하고 있어요.</p>
  if (!canEdit(suggestion)) return <div className="space-y-3"><p className="text-caption text-ink-sub">지금은 생성할 수 없는 추천이에요. ({SUGGESTION_STATUS_LABEL[suggestion.status] ?? suggestion.status})</p><Link to="/benefits" className="font-bold text-woori-deep underline">쿠폰 생성으로 돌아가기</Link></div>
  return <section className="flex min-w-0 flex-col gap-4"><h2 className="text-h1 font-bold text-ink">STEP 1. 쿠폰 만들기</h2><p className="text-caption text-ink-sub">AI 추천을 확인하거나 조건을 바꾸고, 다음 단계에서 최종 승인해 주세요.</p><div className="flex min-w-0 flex-col gap-4 rounded-card border border-line p-4 sm:p-6"><EditForm key={suggestion.suggestionId} suggestion={suggestion} edit={edit} creation onNext={next} onCancel={() => navigate('/benefits')} /></div></section>
}
