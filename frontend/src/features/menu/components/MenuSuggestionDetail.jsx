import { useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { ExternalLink } from 'lucide-react'
import { Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { useMenuActions, useMenuCategories, useNewMenuSuggestion } from '@/features/menu/queries'
import {
  DATA_GAP_LABEL, SUGGESTION_COST_STATUS, categoryOf, changeText, fetchedAtText, suggestedCostRateNote, rowsFromSuggestion, seasonOf, suggestionDraft, trendSourceLink,
  toMenuRequest, toRecipeItems, trendSummary, unitLabel, validateMenuDraft, validateRecipeRows,
} from '@/features/menu/menuModel'
import { CategoryCreator, MenuPriceField, MenuSelect, MenuTextField } from './MenuFields'
import RecipeEditor from './RecipeEditor'

const Section = ({ title, children }) => <section className="flex flex-col gap-2"><h3 className="text-label font-bold text-ink">{title}</h3>{children}</section>

/** 추천 근거: 판매 분석 · 트렌드 · 계절 · 사장님 요청 · 부족한 자료. 숫자는 서버 · AI 가 받은 값 그대로이고, 트렌드는 상대 관심도다 */
function Evidence({ detail }) {
  const trends = trendSummary(detail.trends)
  const source = trendSourceLink(detail.trends)
  const season = seasonOf(detail.baseDate)
  return (
    <div className="flex flex-col gap-4">
      {detail.reason && <p className="rounded-input bg-woori-tint p-3 text-label leading-relaxed text-ink">{detail.reason}</p>}
      {(season || detail.focus) && <p className="text-caption text-ink-sub">{season && <>기준 날짜 {detail.baseDate} · {season} 메뉴 우선</>}{season && detail.focus && ' · '}{detail.focus && <>요청한 방향: “{detail.focus}”</>}</p>}
      <Section title="판매 근거">
        {detail.sales ? <div className="grid gap-2 sm:grid-cols-2">
          {[['인기 메뉴', detail.sales.popular], ['판매가 줄어든 메뉴', detail.sales.poor]].map(([label, rows]) => <div key={label} className="rounded-lg bg-surface-muted p-3 text-caption">
            <p className="font-bold text-ink">{label} <span className="font-normal text-ink-sub">({detail.sales.from} ~ {detail.sales.to})</span></p>
            {rows?.length ? rows.map((row) => <p key={row.menuId} className="mt-1 text-ink">{row.menuName} · {row.quantity == null ? '확인 불가' : won(row.quantity) + '개'} · {changeText(row.changeRate)}</p>) : <p className="mt-1 text-ink-sub">해당 메뉴 없음</p>}
          </div>)}
        </div> : <p className="text-caption text-ink-sub">판매 자료 없이 추천했어요.</p>}
      </Section>
      <Section title="검색 트렌드 (네이버 데이터랩)">
        {!trends ? <p className="text-caption text-ink-sub">트렌드를 조회하지 않았어요.</p>
          : !trends.available ? <>
              <p className="text-caption text-ink-sub">트렌드를 조회하지 못해 매장 자료로만 추천했어요{trends.reason === 'NOT_CONFIGURED' ? ' (검색 API 미설정)' : ''}.</p>
              {detail.keywords?.length > 0 && <p className="text-caption text-ink-sub">살펴보려던 검색어: {detail.keywords.join(', ')}</p>}
            </>
            : <>
              {trends.rows.length > 0 && <p className="text-caption text-ink-sub">추천 전에 살펴본 검색어예요. 추천 메뉴 이름과 다를 수 있어요.</p>}
              {trends.rows.map((row) => <p key={row.keyword} className="rounded-lg bg-surface-muted px-3 py-2 text-caption text-ink"><strong>{row.keyword}</strong> · 12주 전 {row.first ?? '자료 적음'} → 최근 주 {row.latest ?? '자료 적음'} · 12주 최고 {row.peak ?? '—'}{trends.totalWeeks ? ` · 자료 있는 주 ${row.weeks}/${trends.totalWeeks}주` : ''}</p>)}
              <p className="text-caption text-ink-sub">{trends.startDate} ~ {trends.endDate} 주별 상대 관심도(0~100)예요. 검색 횟수나 예상 판매량이 아니에요. 검색이 적은 주는 자료가 없어요.{trends.fetchedAt ? ` ${fetchedAtText(trends.fetchedAt)}.` : ''}{trends.mock ? ' 지금은 예시 데이터예요.' : ''}</p>
              {source && <p className="text-caption text-ink-sub"><a href={source.url} target="_blank" rel="noopener noreferrer" className="inline-flex min-h-11 items-center gap-1 font-bold text-woori-deep underline">{source.label}<ExternalLink size={13} aria-hidden="true" /><span className="sr-only">(새 탭에서 열림)</span></a> · 위 검색어와 기간으로 직접 조회하면 같은 추이를 볼 수 있어요.</p>}
            </>}
      </Section>
      {detail.dataGaps.length > 0 && <ul className="flex flex-col gap-1 text-caption text-ink-sub">{detail.dataGaps.map((gap) => <li key={gap}>· {DATA_GAP_LABEL[gap] ?? gap}</li>)}</ul>}
    </div>
  )
}

/** 원가 · 추천 판매가 (서버 계산). 계산할 수 없으면 0원이 아니라 이유를 보여 준다 */
function Price({ detail }) {
  return (
    <div className="flex flex-col gap-2 rounded-input border border-line p-3 text-caption">
      {detail.costStatus === 'COMPLETE' ? <dl className="grid grid-cols-3 gap-2">
        <div><dt className="text-ink-sub">예상 원가</dt><dd className="num mt-1 font-bold text-ink">{won(Math.round(Number(detail.cost)))}원</dd></div>
        <div><dt className="text-ink-sub">추천 판매가</dt><dd className="num mt-1 font-bold text-woori-deep">{won(Number(detail.suggestedPrice))}원</dd></div>
        <div><dt className="text-ink-sub">1개당 이익</dt><dd className="num mt-1 font-bold text-ink">{won(Math.round(Number(detail.suggestedGrossProfit)))}원</dd></div>
      </dl> : <p className="font-bold text-warning">{SUGGESTION_COST_STATUS[detail.costStatus] ?? '원가를 계산하지 못했어요.'}</p>}
      {detail.suggestedCostRate != null && <p className="text-ink-sub">추천 판매가로 팔면 원가율 <strong className="num text-ink">{Number(detail.suggestedCostRate)}%</strong>{suggestedCostRateNote(detail) && ` (${suggestedCostRateNote(detail)})`}</p>}
      <p className="text-ink-sub">추천 판매가 = 원가 ÷ 목표 원가율 {Number(detail.targetCostRate)}%{detail.targetCostRateDefault ? ' (기본값)' : ''}, 100원 단위 반올림</p>
      {detail.categoryPrice && <p className="text-ink-sub">같은 카테고리 메뉴 가격대: {won(Number(detail.categoryPrice.min))}원 ~ {won(Number(detail.categoryPrice.max))}원 ({detail.categoryPrice.count}개)</p>}
    </div>
  )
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
    <div className="flex flex-col gap-5 pb-4">
      <div><div className="flex flex-wrap items-center gap-2"><h2 className="text-h2 font-bold text-ink">{data.menuName}</h2>{data.category && <Pill tone="gray">{data.category}</Pill>}{data.addedMenuId && <Pill tone="ok">메뉴 추가됨</Pill>}</div>{data.description && <p className="mt-1 text-caption text-ink-sub">{data.description}</p>}</div>
      <Evidence detail={data} />
      <Section title="레시피 초안">
        <ul className="flex flex-col gap-1.5">{data.lines.map((line, index) => <li key={index} className="flex flex-wrap items-center gap-2 text-label text-ink">
          <span>{line.itemName} <strong className="num">{won(Number(line.quantity))}{unitLabel(line.unit)}</strong></span>
          {line.reason === 'NEW_ITEM' ? <Pill tone="amber">새 재료</Pill> : line.ok ? <Pill tone="gray">매장 재료</Pill> : <Pill tone="amber">확인 필요</Pill>}
        </li>)}</ul>
      </Section>
      <Price detail={data} />
      {data.addedMenuId
        ? <div className="flex flex-col gap-2 border-t border-line pt-4"><p className="text-label text-ink">이 추천으로 이미 메뉴를 추가했어요.</p><Link to={'/menu/recommendations/added?menuId=' + data.addedMenuId} className="text-label font-bold text-woori-deep underline">추가한 메뉴 보기</Link></div>
        : <AddForm key={data.suggestionId} detail={data} categories={categories.data} />}
    </div>
  )
}
