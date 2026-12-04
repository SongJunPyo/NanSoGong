import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { Plus, X } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, Field, H1, H2, KV, Label, P } from '@/components/common/ui'
import { SegmentedControl } from '@/components/ui/segmented-control'
import { toast } from '@/components/ui/toast'
import { useMenus } from '@/features/menu/queries'
import { useCouponEdit, useCouponReadScope, useCouponSuggestion } from '@/features/coupon/queries'
import { SUGGESTION_STATUS_LABEL, budgetAfterText, canDecide, marginText, money } from '@/features/coupon/promotionModel'
import {
  CHANGE_REASONS, DAYS, MAX_TIME_RANGES, canEdit, changeReasonText, conditionFromForm, formFromPayload, rejectedValidation,
} from '@/features/coupon/promotionEditModel'

const cx = (...a) => a.filter(Boolean).join(' ')
const INPUT = 'h-[52px] w-full min-w-0 rounded-input bg-surface-muted px-4 text-body font-medium text-ink outline-none focus:ring-2 focus:ring-woori-blue'

/** 15 쿠폰 조건 수정 (UF-07 4 · UF-19 2A 수정 이유) — 주소의 id 는 고칠 추천(제안) 번호 */
export default function PromotionEditPage() {
  const { id } = useParams()
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="조건 수정">
      {!memberId || !storeId ? <Card><P>로그인하고 매장을 선택하면 고칠 수 있어요.</P><Link to="/" className="font-bold text-woori-deep underline">홈으로</Link></Card>
        : <PromotionEdit key={`${memberId}:${sessionEpoch}:${storeId}:${id}`} id={id} />}
    </Screen>
  )
}

function PromotionEdit({ id }) {
  const query = useCouponSuggestion(id)
  const navigate = useNavigate()
  // 저장 · 이동은 폼보다 위에 둔다: 저장 뒤 다시 읽은 추천이 대체됨(SUPERSEDED)이면 폼이 사라지기 때문이다
  const edit = useCouponEdit(id, {
    onSaved: (saved) => {
      toast('고친 조건으로 새 버전을 저장했어요')
      navigate(`/promotions/${saved.suggestionId}`, { replace: true })
    },
  })
  const s = query.data
  if (query.isError && !s)
    return (
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{query.error.message}</p>
        <Button variant="outline" onClick={() => query.refetch()} disabled={query.isFetching}>다시 불러오기</Button>
      </Card>
    )
  if (!s) return <p role="status" className="py-8 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>
  if (edit.isSuccess) return <p role="status" className="py-8 text-center text-label text-ink-sub">새 버전으로 이동하고 있어요…</p>
  if (!canEdit(s))
    return (
      <Card tone="line">
        <P>{s.suggestionType !== 'COUPON' ? '쿠폰 추천이 아니에요.'
          : s.evidence?.stage === 'PRECHECK' ? '조건 없이 보류된 추천이라 고칠 수 없어요. 보완 항목을 해결한 뒤 다시 추천받아 주세요.'
            : `지금은 고칠 수 없는 추천이에요 (${SUGGESTION_STATUS_LABEL[s.status] ?? s.status}).`}</P>
        <Button variant="outline" to={`/promotions/${s.suggestionId}`}>추천 상세로</Button>
      </Card>
    )
  // 처음 읽은 내용으로 폼을 만든다 (다시 읽혀도 작성 중인 입력을 덮지 않는다)
  return <EditForm suggestion={s} edit={edit} />
}

export function EditForm({ suggestion, edit, creation = false, revision = false, onNext, onCancel }) {
  const menus = useMenus()
  const [form, setForm] = useState(() => formFromPayload(suggestion.payload))
  const [errors, setErrors] = useState({})
  const [chip, setChip] = useState(null)
  const [reasonText, setReasonText] = useState('')
  // 입력을 바꾸면 이전 확인 문구는 지운다 (저장을 누를 때 다시 확인)
  const set = (key) => (value) => { setForm((f) => ({ ...f, [key]: value })); setErrors({}) }
  const toggle = (key, value) => set(key)(form[key].includes(value) ? form[key].filter((v) => v !== value) : [...form[key], value])

  // 고를 수 있는 메뉴: 판매 중인 기본 메뉴 + 이미 고른 메뉴 (판매 중지 · 삭제됐으면 표시해서 빼게 한다)
  const options = (menus.data ?? []).filter((m) => m.menuType === 'MENU' && ((!m.deletedAt && m.saleStatus !== 'INACTIVE') || form.menuIds.includes(m.id)))
  const unknownIds = form.menuIds.filter((menuId) => !(menus.data ?? []).some((m) => m.id === menuId))
  const rejected = rejectedValidation(edit.error)

  const submit = () => {
    const result = conditionFromForm(form)
    if (result.errors) { setErrors(result.errors); return }
    const original = conditionFromForm(formFromPayload(suggestion.payload))
    if (creation && canDecide(suggestion) && JSON.stringify(result.condition) === JSON.stringify(original.condition)) { onNext(); return }
    edit.mutate({ condition: result.condition, changeReason: changeReasonText(chip, reasonText) })
  }

  return (
    <>
      <Eyebrow>{suggestion.title} · {suggestion.version}번째 버전</Eyebrow>
      <H1>{revision ? '쿠폰 조건 수정' : creation ? '추천 조건을 확인해 주세요' : '바꾸고 싶은 조건을\n수정하세요'}</H1>
      <P tone="mute" small>저장하면 서버가 지금 원가 · 예산 · 진행 중인 쿠폰으로 다시 검증해요. 통과해야 새 버전으로 저장돼요.</P>

      <Field label="쿠폰 이름" value={form.name} onChange={(e) => set('name')(e.target.value)} maxLength={100} />
      <FieldError text={errors.name} />

      <div className="flex flex-col gap-2">
        <Label>적용 메뉴</Label>
        {menus.isError && <p role="alert" className="text-caption text-danger">메뉴 목록을 불러오지 못했어요: {menus.error.message}</p>}
        {!menus.data && !menus.isError && <p role="status" className="text-caption text-ink-sub">메뉴를 불러오고 있어요…</p>}
        <div className="flex flex-wrap gap-2">
          {options.map((m) => (
            <Toggle key={m.id} on={form.menuIds.includes(m.id)} onClick={() => toggle('menuIds', m.id)}>
              {m.name}{m.deletedAt ? ' (삭제됨)' : m.saleStatus === 'INACTIVE' ? ' (판매 중지)' : ''}
            </Toggle>
          ))}
          {unknownIds.map((menuId) => <Toggle key={menuId} on onClick={() => toggle('menuIds', menuId)}>메뉴 #{menuId} (목록에 없음)</Toggle>)}
        </div>
        <FieldError text={errors.menuIds} />
      </div>

      <div className="flex flex-col gap-2">
        <Label>할인</Label>
        <SegmentedControl label="할인 방식" size="sm" value={form.discountType} onChange={set('discountType')}
          items={[{ value: 'AMOUNT', label: '금액(원)' }, { value: 'RATE', label: '비율(%)' }]} />
        <div className="flex items-center gap-2">
          <input aria-label={form.discountType === 'RATE' ? '할인율 (%)' : '할인액 (원)'} inputMode="decimal" className={INPUT}
            value={form.discountValue} onChange={(e) => set('discountValue')(e.target.value)} />
          <span className="shrink-0 text-label text-ink-sub">{form.discountType === 'RATE' ? '%' : '원'}</span>
        </div>
        <FieldError text={errors.discountValue} />
      </div>

      <div className="flex flex-col gap-2">
        <Label>기간</Label>
        <div className="grid grid-cols-[1fr_auto_1fr] items-center gap-2">
          <input type="date" aria-label="시작일" className={INPUT} value={form.validFrom} onChange={(e) => set('validFrom')(e.target.value)} />
          <span className="text-ink-sub">~</span>
          <input type="date" aria-label="종료일" className={INPUT} value={form.validTo} onChange={(e) => set('validTo')(e.target.value)} />
        </div>
        <FieldError text={errors.period} />
      </div>

      <div className="flex flex-col gap-2">
        <Label>요일</Label>
        <div className="flex flex-wrap gap-2">
          {DAYS.map((day) => <Toggle key={day.value} on={form.daysOfWeek.includes(day.value)} onClick={() => toggle('daysOfWeek', day.value)}>{day.label}</Toggle>)}
        </div>
        <P tone="mute" small>{form.daysOfWeek.length ? '고른 요일에만 써요.' : '아무것도 고르지 않으면 매일이에요.'}</P>
      </div>

      <div className="flex flex-col gap-2">
        <Label>이용 시간</Label>
        {form.timeRanges.map((range, i) => (
          <div key={i} className="grid grid-cols-[1fr_auto_1fr_auto] items-center gap-2">
            <input type="time" aria-label={`${i + 1}번째 시작 시각`} className={INPUT} value={range.start}
              onChange={(e) => set('timeRanges')(form.timeRanges.map((r, j) => (j === i ? { ...r, start: e.target.value } : r)))} />
            <span className="text-ink-sub">~</span>
            <input type="time" aria-label={`${i + 1}번째 끝 시각`} className={INPUT} value={range.end}
              onChange={(e) => set('timeRanges')(form.timeRanges.map((r, j) => (j === i ? { ...r, end: e.target.value } : r)))} />
            <button type="button" aria-label={`${i + 1}번째 시간대 빼기`} onClick={() => set('timeRanges')(form.timeRanges.filter((_, j) => j !== i))}
              className="flex size-11 items-center justify-center rounded-lg text-ink-sub hover:text-ink"><X size={18} aria-hidden="true" /></button>
          </div>
        ))}
        {form.timeRanges.length < MAX_TIME_RANGES && (
          <button type="button" onClick={() => set('timeRanges')([...form.timeRanges, { start: '14:00', end: '17:00' }])}
            className="inline-flex min-h-11 items-center gap-1 self-start text-label font-bold text-woori-deep"><Plus size={16} aria-hidden="true" />시간대 추가</button>
        )}
        <P tone="mute" small>{form.timeRanges.length ? '자정을 넘기는 시간대는 두 구간으로 나눠요.' : '시간대가 없으면 하루 종일이에요.'}</P>
        <FieldError text={errors.timeRanges} />
      </div>

      <div className="grid grid-cols-2 gap-2">
        <Field label="발행 수량 (장)" value={form.issueQty} onChange={(e) => set('issueQty')(e.target.value)} />
        <Field label="사용 한도 (회, 선택)" value={form.usageLimitQty} onChange={(e) => set('usageLimitQty')(e.target.value)} />
      </div>
      <FieldError text={errors.issueQty ?? errors.usageLimitQty} />

      <label className="flex flex-col gap-2">
        <Label>{revision ? '쿠폰 운영 목적' : '추천 이유'}</Label>
        <textarea rows={3} maxLength={500} value={form.reason} onChange={(e) => set('reason')(e.target.value)}
          className="w-full rounded-input bg-surface-muted p-4 text-body text-ink outline-none focus:ring-2 focus:ring-woori-blue" />
      </label>
      <FieldError text={errors.reason ?? errors.goal} />

      <div className="flex flex-col gap-2">
        <p className="text-base font-bold text-ink">수정한 이유를 알려주세요 (선택)</p>
        <div className="flex flex-wrap gap-2">
          {CHANGE_REASONS.map((label) => <Toggle key={label} on={chip === label} onClick={() => setChip(chip === label ? null : label)}>{label}</Toggle>)}
        </div>
        <Field label="직접 입력 (선택)" placeholder="예: 오후 3시 이후에 손님이 더 없어요" value={reasonText} onChange={(e) => setReasonText(e.target.value)} maxLength={300} />
      </div>

      {rejected && <Rejected validation={rejected} />}
      {edit.error && !rejected && <p role="alert" className="text-label text-danger">{edit.error.message}</p>}
      <Button full={!creation} className={creation ? 'self-start' : undefined} onClick={submit} disabled={edit.isPending}>{edit.isPending ? '검증하는 중…' : revision ? '다음 · 수정 내용 확인' : creation ? '다음' : '이 조건으로 다시 검증하고 저장'}</Button>
      {creation || revision ? <Button variant="text" full={false} onClick={onCancel}>돌아가기</Button> : <Button variant="outline" to={`/promotions/${suggestion.suggestionId}`}>취소</Button>}
    </>
  )
}

/** 422: 서버가 다시 계산한 값과 문제. 저장되지 않았다 */
function Rejected({ validation }) {
  const calculated = validation.calculated
  return (
    <Card tone="warn">
      <H2>이 조건은 저장하지 않았어요</H2>
      <ul className="list-disc pl-5 text-label text-ink">
        {(validation.issues ?? []).map((issue, i) => <li key={i}>{issue.message || '조건을 확인해 주세요.'}</li>)}
      </ul>
      {calculated && (
        <>
          <KV label="최대 할인 부담" value={money(calculated.maxDiscountAmount)} />
          <KV label="예상 마진율" value={marginText(calculated)} />
          <KV label="월 예산" value={budgetAfterText(validation)} />
        </>
      )}
    </Card>
  )
}

function Toggle({ on, onClick, children }) {
  return (
    <button type="button" aria-pressed={on} onClick={onClick}
      className={cx('min-h-9 rounded-chip px-3.5 py-2 text-[13px]', on ? 'bg-woori-deep font-bold text-white' : 'bg-surface-muted font-medium text-ink-sub')}>
      {children}
    </button>
  )
}

const FieldError = ({ text }) => (text ? <p role="alert" className="text-caption text-danger">{text}</p> : null)
