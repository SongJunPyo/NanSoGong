import { useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { useMenuActions, useMenuCategories, useNewMenuSuggestion } from '@/features/menu/queries'
import {
  DATA_GAP_LABEL, SUGGESTION_COST_STATUS, categoryOf, changeText, rowsFromSuggestion,
  suggestionDraft, toMenuRequest, toRecipeItems, unitLabel, validateMenuDraft, validateRecipeRows,
} from '@/features/menu/menuModel'
import { recommendationMode } from '../menuRecommendationModel'
import MenuSearchTrendPanel from './MenuSearchTrendPanel'
import { CategoryCreator, MenuPriceField, MenuSelect, MenuTextField } from './MenuFields'
import RecipeEditor from './RecipeEditor'

const Section = ({ title, children }) => <section className="flex flex-col gap-3 rounded-card border border-line bg-white p-4"><h3 className="text-label font-bold text-ink">{title}</h3>{children}</section>
const money = (value) => value == null || !Number.isFinite(Number(value)) ? '확인 불가' : `${won(Math.round(Number(value)))}원`

/** 재료 모드는 검색 영역을 표시하지 않는다. 트렌드 모드는 저장 검색어를 최근 2주로 새로 조회한다. */
function Evidence({ detail }) {
  return <>
    <section className="flex flex-col gap-2 rounded-card bg-woori-tint p-4">
      <h3 className="text-label font-bold text-ink">AI 추천 이유</h3>
      <p className="text-label leading-relaxed text-ink">{detail.reason || '저장된 추천 이유가 없어요.'}</p>
    </section>
    {recommendationMode(detail) !== 'STOCK' && <MenuSearchTrendPanel keywords={detail.keywords} />}
  </>
}

/** 재료별 금액은 서버 사용량×관리 단위 단가의 표시값이며 합계·판매가·이익은 서버 계산값을 사용한다. */
function Price({ detail }) {
  return <Section title={detail.categoryGroup === 'DRINK' ? '1잔 원가' : '1개 원가'}>
    <dl className="flex flex-col gap-2">
      {detail.lines.map((line, index) => <div key={index} className="flex items-start justify-between gap-3 text-caption">
        <dt className="min-w-0 text-ink">{line.itemName} <span className="num">{Number(line.quantity).toLocaleString('ko-KR', { maximumFractionDigits: 3 })}{unitLabel(line.unit)}</span>{!line.ok && <span className="ml-1 text-warning">{line.reason === 'NEW_ITEM' ? '새 재료' : '확인 필요'}</span>}</dt>
        <dd className="num shrink-0 text-ink">{line.ok && line.unitCost != null ? money(Number(line.quantity) * Number(line.unitCost)) : '확인 불가'}</dd>
      </div>)}
      <div className="mt-1 flex items-start justify-between gap-3 border-t border-line pt-3 text-label font-bold text-ink"><dt>원가{detail.suggestedCostRate != null && ` (원가율 ${Number(detail.suggestedCostRate)}%)`}</dt><dd className="num shrink-0">{money(detail.cost)}</dd></div>
      <div className="flex items-start justify-between gap-3 text-caption font-bold text-woori-deep"><dt>{detail.suggestedPrice == null ? '남는 금액' : `판매가 ${money(detail.suggestedPrice)} 기준 남는 금액`}</dt><dd className="num shrink-0">{money(detail.suggestedGrossProfit)}</dd></div>
    </dl>
    {detail.costStatus !== 'COMPLETE' && <p className="text-caption text-warning">{SUGGESTION_COST_STATUS[detail.costStatus] ?? '원가 확인이 필요해요.'}</p>}
    <p className="text-[11px] text-ink-sub">인건비·임대료·수수료·세금 제외 · 재료별 금액은 원 단위 반올림</p>
    <details className="text-caption text-ink-sub"><summary className="min-h-11 cursor-pointer content-center font-medium">판매가 계산 기준</summary>
      <p className="mt-1">추천 판매가 = 원가 ÷ 목표 원가율 {Number(detail.targetCostRate)}%{detail.targetCostRateDefault ? ' (기본값)' : ''}, 100원 단위 반올림</p>
      {detail.categoryPrice && <p className="mt-1">같은 카테고리 가격대: {money(detail.categoryPrice.min)} ~ {money(detail.categoryPrice.max)} ({detail.categoryPrice.count}개)</p>}
    </details>
  </Section>
}

/** 추가 정보는 접어 두되 저장된 판매 근거·요청·부족한 자료를 유지한다. */
function DataNotes({ detail }) {
  return <details className="rounded-input border border-line bg-white p-3 text-caption text-ink-sub">
    <summary className="min-h-11 cursor-pointer content-center font-bold">자료 기준·요청 보기</summary>
    {detail.baseDate && <p className="mt-2">추천 기준 날짜 {detail.baseDate}</p>}
    {detail.focus && <p className="mt-2 break-words">요청: {detail.focus}</p>}
    {detail.sales ? <div className="mt-3 flex flex-col gap-2">
      {[['인기 메뉴', detail.sales.popular], ['판매가 줄어든 메뉴', detail.sales.poor]].map(([label, rows]) => <div key={label}>
        <p className="font-bold text-ink">{label} ({detail.sales.from} ~ {detail.sales.to})</p>
        {rows?.length ? rows.map((row) => <p key={row.menuId} className="mt-1">{row.menuName} · {row.quantity == null ? '확인 불가' : won(row.quantity) + '개'} · {changeText(row.changeRate)}</p>) : <p>해당 메뉴 없음</p>}
      </div>)}
    </div> : <p className="mt-2">판매 자료 없이 추천했어요.</p>}
    {detail.dataGaps?.length > 0 && <ul className="mt-3 flex flex-col gap-1">{detail.dataGaps.map((gap) => <li key={gap}>· {DATA_GAP_LABEL[gap] ?? gap}</li>)}</ul>}
  </details>
}

/**
 * 추천 메뉴 바로 추가 (UF-16 4단계): 이름 · 카테고리 · 판매가 · 레시피를 확인 · 보완하고 '메뉴 추가하기'. 승인 대기 없음.
 * 새 재료는 재고 품목을 먼저 등록하고 고른다. 같은 추천으로 다시 누르면 서버가 처음 만든 메뉴를 돌려준다.
 */
function AddForm({ detail, categories }) {
  const navigate = useNavigate()
  const action = useMenuActions()
  const [draft, setDraft] = useState(() => suggestionDraft(detail, categories))
  const [rows, setRows] = useState(() => rowsFromSuggestion(detail))
  const [confirmed, setConfirmed] = useState(false)
  const [error, setError] = useState('')
  const lock = useRef(false)
  const set = (key, value) => setDraft((current) => ({ ...current, [key]: value }))
  const category = categoryOf(categories, draft.category)
  const add = async () => {
    if (lock.current) return
    const message = validateMenuDraft(draft, categories) || validateRecipeRows(rows)
      || (rows.length === 0 ? '레시피 재료를 한 줄 이상 넣어 주세요.' : '') || (!confirmed ? '재료와 사용량을 확인한 뒤 확인에 체크해 주세요.' : '')
    if (message) { setError(message); return }
    lock.current = true; setError('')
    try {
      const menu = await action.mutateAsync((api, storeId) => api.addSuggestedMenu(storeId, detail.suggestionId, { menu: toMenuRequest(draft, categories), items: toRecipeItems(rows) }))
      toast('메뉴를 추가했어요.')
      navigate('/menu/recommendations/added?menuId=' + menu.id)
    } catch (err) { setError(err.message) }
    finally { lock.current = false }
  }
  return (
    <div className="flex flex-col gap-4 border-t border-line pt-4">
      <h3 className="text-body font-bold text-ink">메뉴로 추가하기</h3>
      <p className="text-caption text-ink-sub">추천 내용을 확인하고 필요한 부분만 고쳐 주세요. 앱 메뉴에 바로 등록되고, POS 판매는 따로 시작해야 해요.</p>
      <MenuTextField label="메뉴명 *" value={draft.name} maxLength={100} onChange={(event) => set('name', event.target.value)} />
      <div className="grid grid-cols-2 gap-3">
        <MenuSelect label="카테고리 *" value={category?.name ?? draft.category} onChange={(event) => set('category', event.target.value)}>
          <option value="">카테고리 선택</option>
          {!category && draft.category && <option value={draft.category}>{draft.category} (새 이름)</option>}
          {categories.map((entry) => <option key={entry.name} value={entry.name}>{entry.name}</option>)}
        </MenuSelect>
        <MenuPriceField label="판매가 *" value={draft.price} onChange={(value) => set('price', value)} />
      </div>
      <CategoryCreator onAdded={(name) => set('category', name)} />
      {category?.seasonal && <div className="grid grid-cols-2 gap-3">{[['seasonStartMonth', '시즌 시작 월'], ['seasonEndMonth', '시즌 종료 월']].map(([key, label]) => <MenuSelect key={key} label={label} value={draft[key]} onChange={(event) => set(key, Number(event.target.value))}>{Array.from({ length: 12 }, (_, index) => <option key={index} value={index + 1}>{index + 1}월</option>)}</MenuSelect>)}</div>}
      <RecipeEditor rows={rows} onChange={(next) => { setRows(next); setConfirmed(false) }} />
      <label className="flex min-h-11 items-start gap-2 rounded-input border border-line p-3 text-caption text-ink"><input type="checkbox" checked={confirmed} onChange={(event) => setConfirmed(event.target.checked)} className="mt-0.5 accent-woori-deep" /><span>재료 · 사용량 · 단위를 확인했어요. 이 레시피로 메뉴를 추가합니다.</span></label>
      {error && <p role="alert" className="rounded-input bg-danger-bg p-3 text-label text-danger">{error}</p>}
      <ButtonLoading loading={action.isPending} loadingText="추가하는 중..." onClick={add}>메뉴 추가하기</ButtonLoading>
    </div>
  )
}

/** 추천 한 건 상세 (UF-16 3단계): 근거 · 레시피 초안 · 원가 · 메뉴 추가하기 */
export default function MenuSuggestionDetail({ suggestionId }) {
  const detail = useNewMenuSuggestion(suggestionId)
  const categories = useMenuCategories()
  if (detail.error || categories.error) return <p role="alert" className="text-label text-danger">{(detail.error ?? categories.error).message}</p>
  if (!detail.data || !categories.data) return <p role="status" className="py-6 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>
  const data = detail.data
  return (
    <div className="flex flex-col gap-4 bg-surface-muted/40 pb-4">
      <div className="flex flex-wrap items-center gap-2"><h2 className="text-h2 font-bold text-ink">{data.menuName}</h2>{data.category && <Pill tone="gray">{data.category}</Pill>}{data.addedMenuId && <Pill tone="ok">메뉴 추가됨</Pill>}</div>
      <Evidence detail={data} />
      <Price detail={data} />
      <Section title="레시피 초안">
        <ul className="flex flex-col gap-2">{data.lines.map((line, index) => <li key={index} className="flex flex-wrap items-center gap-2 text-label text-ink"><span>{line.itemName} <strong className="num">{Number(line.quantity).toLocaleString('ko-KR', { maximumFractionDigits: 3 })}{unitLabel(line.unit)}</strong></span>{line.reason === 'NEW_ITEM' && <Pill tone="amber">새 재료</Pill>}</li>)}</ul>
        {data.description && <p className="whitespace-pre-line text-caption leading-relaxed text-ink-sub">{data.description}</p>}
      </Section>
      <DataNotes detail={data} />
      {data.addedMenuId
        ? <div className="flex flex-col gap-2 border-t border-line pt-4"><p className="text-label text-ink">이 추천으로 이미 메뉴를 추가했어요.</p><Link to={'/menu/recommendations/added?menuId=' + data.addedMenuId} className="text-label font-bold text-woori-deep underline">추가한 메뉴 보기</Link></div>
        : <details className="rounded-card border border-line bg-white p-4"><summary className="min-h-11 cursor-pointer content-center text-label font-bold text-woori-deep">메뉴로 추가하기</summary><AddForm key={data.suggestionId} detail={data} categories={categories.data} /></details>}
    </div>
  )
}
