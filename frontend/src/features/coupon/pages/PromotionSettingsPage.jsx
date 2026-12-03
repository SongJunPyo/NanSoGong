import { useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { Plus, X } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, Label, P } from '@/components/common/ui'
import { SegmentedControl } from '@/components/ui/segmented-control'
import { toast } from '@/components/ui/toast'
import { useMenus } from '@/features/menu/queries'
import { useCouponReadScope, useCouponSettings, useSaveCouponSettings } from '@/features/coupon/queries'
import { GOALS, MAX_EXCLUDED_HOURS, formFromSettings, needsGoalAgain, settingsFromForm } from '@/features/coupon/promotionSettingsModel'

const cx = (...a) => a.filter(Boolean).join(' ')
const INPUT = 'h-[52px] w-full min-w-0 rounded-input bg-surface-muted px-4 text-body font-medium text-ink outline-none focus:ring-2 focus:ring-woori-blue'

/** 54 프로모션 운영 설정 (UF-07 1) — 프로모션 화면(14-0)의 [프로모션 운영 설정]으로 열고, 저장하면 들어온 화면으로 돌아간다 */
export default function PromotionSettingsPage() {
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="프로모션 운영 설정">
      {!memberId || !storeId ? <Card><P>로그인하고 매장을 선택하면 설정할 수 있어요.</P><Link to="/" className="font-bold text-woori-deep underline">홈으로</Link></Card>
        : <PromotionSettings key={`${memberId}:${sessionEpoch}:${storeId}`} />}
    </Screen>
  )
}

function PromotionSettings() {
  const query = useCouponSettings()
  if (query.isError && !query.data)
    return (
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{query.error.message}</p>
        <Button variant="outline" onClick={() => query.refetch()} disabled={query.isFetching}>다시 불러오기</Button>
      </Card>
    )
  if (!query.data) return <p role="status" className="py-8 text-center text-label text-ink-sub">설정을 불러오고 있어요…</p>
  // 처음 읽은 설정으로 폼을 만든다 (다시 읽혀도 작성 중인 입력을 덮지 않는다)
  return <SettingsForm settings={query.data} />
}

function SettingsForm({ settings }) {
  const navigate = useNavigate()
  const location = useLocation()
  const save = useSaveCouponSettings()
  const menus = useMenus()
  const [form, setForm] = useState(() => formFromSettings(settings))
  const [errors, setErrors] = useState({})
  // 입력을 바꾸면 이전 확인 문구는 지운다 (저장을 누를 때 다시 확인)
  const set = (key) => (value) => { setForm((f) => ({ ...f, [key]: value })); setErrors({}) }
  const toggleMenu = (id) => set('excludedMenuIds')(form.excludedMenuIds.includes(id) ? form.excludedMenuIds.filter((v) => v !== id) : [...form.excludedMenuIds, id])

  // 제외할 수 있는 메뉴: 기본 메뉴만 (옵션은 서버가 400). 삭제 · 판매 중지 메뉴도 이미 골라 둔 것이면 보여 줘서 뺄 수 있게 한다
  const options = (menus.data ?? []).filter((m) => m.menuType === 'MENU' && ((!m.deletedAt && m.saleStatus !== 'INACTIVE') || form.excludedMenuIds.includes(m.id)))
  const unknownIds = menus.data ? form.excludedMenuIds.filter((id) => !menus.data.some((m) => m.id === id)) : []

  const submit = () => {
    const result = settingsFromForm(form)
    if (result.errors) { setErrors(result.errors); return }
    save.mutate(result.settings, {
      onSuccess: () => {
        toast('프로모션 운영 설정을 저장했어요')
        // 주소로 바로 들어와 돌아갈 화면이 없으면 프로모션 화면으로
        if (location.key === 'default') navigate('/promotions', { replace: true })
        else navigate(-1)
      },
    })
  }

  return (
    <>
      <Eyebrow>AI가 프로모션을 추천할 때 지켜요</Eyebrow>
      {!settings.configured && <P tone="mute" small>아직 저장한 설정이 없어요. 목표와 월 예산을 정해야 AI가 쿠폰을 추천할 수 있어요.</P>}
      {needsGoalAgain(settings) && (
        <Card tone="amber"><P tone="ink" small>저장된 목표를 지금은 쓸 수 없어요 (목표 종류가 바뀌었어요). 목표를 다시 골라 주세요.</P></Card>
      )}

      <div className="flex flex-col gap-2" role="radiogroup" aria-label="목표">
        <Label>목표</Label>
        {GOALS.map((goal) => (
          <button key={goal.value} type="button" role="radio" aria-checked={form.goal === goal.value} onClick={() => set('goal')(goal.value)}
            className={cx('flex min-h-14 flex-col items-start rounded-input px-4 py-2.5 text-left',
              form.goal === goal.value ? 'bg-woori-deep text-white' : 'bg-surface-muted text-ink')}>
            <span className="text-label font-bold">{goal.label}</span>
            <span className={cx('text-caption', form.goal === goal.value ? 'text-white/80' : 'text-ink-sub')}>{goal.desc}</span>
          </button>
        ))}
        <FieldError text={errors.goal} />
      </div>

      <div className="flex flex-col gap-2">
        <Label>월 예산</Label>
        <div className="flex items-center gap-2">
          <input aria-label="월 예산 (원)" inputMode="numeric" className={INPUT} placeholder="예: 300000" value={form.monthlyBudget}
            onChange={(e) => set('monthlyBudget')(e.target.value)} />
          <span className="shrink-0 text-label text-ink-sub">원</span>
        </div>
        <P tone="mute" small>한 달에 시작하는 쿠폰들의 최대 할인 부담 합이 이 금액을 넘지 않게 추천해요.</P>
        <FieldError text={errors.monthlyBudget} />
      </div>

      <div className="flex flex-col gap-2">
        <Label>제외 메뉴</Label>
        {menus.isError && <p role="alert" className="text-caption text-danger">메뉴 목록을 불러오지 못했어요: {menus.error.message}</p>}
        {!menus.data && !menus.isError && <p role="status" className="text-caption text-ink-sub">메뉴를 불러오고 있어요…</p>}
        <div className="flex flex-wrap gap-2">
          {options.map((m) => (
            <Toggle key={m.id} on={form.excludedMenuIds.includes(m.id)} onClick={() => toggleMenu(m.id)}>
              {m.name}{m.deletedAt ? ' (삭제됨)' : m.saleStatus === 'INACTIVE' ? ' (판매 중지)' : ''}
            </Toggle>
          ))}
          {unknownIds.map((id) => <Toggle key={id} on onClick={() => toggleMenu(id)}>메뉴 #{id} (목록에 없음)</Toggle>)}
        </div>
        <P tone="mute" small>{form.excludedMenuIds.length ? `${form.excludedMenuIds.length}개는 쿠폰에 넣지 않아요.` : '고른 메뉴는 쿠폰에 넣지 않아요.'}</P>
        <FieldError text={errors.excludedMenuIds} />
      </div>

      <div className="flex flex-col gap-2">
        <Label>제외 시간대</Label>
        {form.excludedHours.map((range, i) => (
          <div key={i} className="grid grid-cols-[1fr_auto_1fr_auto] items-center gap-2">
            <input type="time" aria-label={`${i + 1}번째 제외 시작 시각`} className={INPUT} value={range.start}
              onChange={(e) => set('excludedHours')(form.excludedHours.map((r, j) => (j === i ? { ...r, start: e.target.value } : r)))} />
            <span className="text-ink-sub">~</span>
            <input type="time" aria-label={`${i + 1}번째 제외 끝 시각`} className={INPUT} value={range.end}
              onChange={(e) => set('excludedHours')(form.excludedHours.map((r, j) => (j === i ? { ...r, end: e.target.value } : r)))} />
            <button type="button" aria-label={`${i + 1}번째 제외 시간대 빼기`} onClick={() => set('excludedHours')(form.excludedHours.filter((_, j) => j !== i))}
              className="flex size-11 items-center justify-center rounded-lg text-ink-sub hover:text-ink"><X size={18} aria-hidden="true" /></button>
          </div>
        ))}
        {form.excludedHours.length < MAX_EXCLUDED_HOURS && (
          <button type="button" onClick={() => set('excludedHours')([...form.excludedHours, { start: '12:00', end: '13:00' }])}
            className="inline-flex min-h-11 items-center gap-1 self-start text-label font-bold text-woori-deep"><Plus size={16} aria-hidden="true" />제외 시간대 추가</button>
        )}
        <P tone="mute" small>점심 피크처럼 할인하지 않을 시간이에요. 자정을 넘기면 두 구간으로 나눠요.</P>
        <FieldError text={errors.excludedHours} />
      </div>

      <div className="flex flex-col gap-2">
        <Label>AI 재조정 한도</Label>
        <SegmentedControl label="재조정 한도" size="sm" value={form.readjustLimit} onChange={set('readjustLimit')}
          items={[{ value: 1, label: '1회' }, { value: 2, label: '2회' }]} />
        <P tone="mute" small>추천 조건이 마진 · 예산 검증을 통과하지 못하면 AI가 이 횟수까지 고쳐요. 그래도 안 되면 보류로 알려 드려요.</P>
        <FieldError text={errors.readjustLimit} />
      </div>

      {save.error && <p role="alert" className="text-label text-danger">{save.error.message}</p>}
      <Button onClick={submit} disabled={save.isPending}>{save.isPending ? '저장하는 중…' : '저장'}</Button>
    </>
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
