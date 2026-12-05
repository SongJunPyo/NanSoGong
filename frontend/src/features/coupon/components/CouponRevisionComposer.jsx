import { useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useCouponManagement, useCouponSettings, useReviseCoupon } from '../queries'
import { EditForm } from '../pages/PromotionEditPage'
import { benefitText, menuText, periodText, scheduleText } from '../promotionModel'
import { useMenuNames } from '../useMenuNames'
import { Button, Card, H1, KV, P } from '@/components/common/ui'
import { newId } from '@/utils/id'
import { todayDateKey } from '@/utils/format'

export default function CouponRevisionComposer({ id }) {
  const query = useCouponManagement(id)
  const settings = useCouponSettings()
  const save = useReviseCoupon(id)
  const menuNames = useMenuNames()
  const navigate = useNavigate()
  const [pending, setPending] = useState(null)
  const key = useRef(null)
  if (save.data) return <div className="space-y-4"><H1>쿠폰을 수정했어요</H1><P>기존 조건과 사용 이력은 보존했어요. 쿠폰 관리에서 POS 반영 상태를 확인해 주세요.</P><Link to="/benefits/performance" state={{ updatedCoupon: save.data.coupon }} className="inline-flex min-h-11 items-center rounded-input bg-woori-deep px-4 font-bold text-white">쿠폰 관리에서 확인</Link></div>
  if (query.isError) return <div><p role="alert" className="text-caption text-danger">{query.error.message}</p><Button variant="text" onClick={() => query.refetch()}>다시 조회</Button></div>
  if (!query.data) return <p role="status">쿠폰을 불러오고 있어요.</p>
  const { coupon, conditions } = query.data
  if (!pending && ((coupon.managementStatus ?? 'ACTIVE') !== 'ACTIVE' || coupon.validTo < todayDateKey())) return <div className="space-y-3"><P>취소·대체되었거나 기간이 끝난 쿠폰은 수정할 수 없어요.</P><Link to="/benefits/performance" className="text-woori-deep underline">쿠폰 관리로 돌아가기</Link></div>
  const payload = { ...conditions, name: coupon.name, goal: conditions.goal ?? settings.data?.goal,
    validFrom: coupon.validFrom < todayDateKey() ? todayDateKey() : coupon.validFrom, validTo: coupon.validTo,
    discountType: conditions.discountType ?? conditions.discount?.type, discountValue: conditions.discountValue ?? conditions.discount?.value,
    issueQty: coupon.issueQty, usageLimitQty: coupon.usageLimitQty, reason: conditions.reason ?? '' }
  const cancel = () => navigate('/benefits/performance')
  if (pending) return <div className="flex flex-col gap-4"><H1>수정 내용을 최종 확인해 주세요</H1><Card><KV label="쿠폰 이름" value={pending.condition.name} /><KV label="할인" value={benefitText(pending.condition)} /><KV label="메뉴" value={menuText(pending.condition.menuIds, menuNames)} /><KV label="기간" value={periodText(pending.condition)} /><KV label="시간" value={scheduleText(pending.condition)} /></Card><P small>확인하면 현재 원가·예산·쿠폰 충돌을 검증해 새 버전으로 저장해요. 기존 쿠폰은 더 이상 새 결제에 적용되지 않으며 과거 사용 기록은 남아요.</P>{save.error && <p role="alert" className="text-caption text-danger">{save.error.message}{save.error.details?.validation?.issues?.map((issue) => ` ${issue.message}`).join('')}</p>}<Button disabled={save.isPending} onClick={() => save.mutate({ key: key.current, body: { condition: pending.condition, expectedRevision: coupon.revision ?? 1, reason: pending.changeReason } })}>{save.isPending ? '저장 중…' : '확인 · 수정 저장'}</Button><Button variant="outline" disabled={save.isPending} onClick={() => setPending(null)}>다시 수정</Button></div>
  return <div className="flex flex-col gap-4"><EditForm key={`${coupon.couponId}:${settings.data?.goal ?? ''}`} suggestion={{ title: coupon.name, version: coupon.revision ?? 1, payload }} edit={{ isPending: false, mutate: (value) => { key.current = newId(); save.reset(); setPending(value) } }} revision onCancel={cancel} /></div>
}
