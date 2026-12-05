import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown, Pencil, Plus, RotateCcw, Search, X } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { Modal } from '@/components/ui/modal'
import { SkeletonCard } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useMenuActions, useMenuCategories, useMenus, useRecipe } from '@/features/menu/queries'
import { GROUPS, SOURCE_LABEL, groupByTemperature, groupOf, isNewMenu, menuState, seasonText, sizeLabel, unitLabel } from '@/features/menu/menuModel'
import MenuTabs from '@/features/menu/components/MenuTabs'
import MenuViewControl from '@/features/menu/components/MenuViewControl'
import MenuForm from '@/features/menu/components/MenuForm'
import MenuOptions from '@/features/menu/components/MenuOptions'
import MenuHistory from '@/features/menu/components/MenuHistory'
import MenuCostSummary from '@/features/menu/components/MenuCostSummary'
import MenuRecommendSection from '@/features/menu/components/MenuRecommendSection'
import { CategoryCreator, MenuSelect } from '@/features/menu/components/MenuFields'

const STATUS_FILTERS = [
  { code: 'SELLING', label: '판매 중', mark: '●', color: 'text-woori-deep' },
  { code: 'SOLD_OUT', label: '품절', mark: '!', color: 'text-[#956000]' },
  { code: 'PAUSED', label: '판매 중지', mark: 'Ⅱ', color: 'text-[#4b5563]' },
  { code: 'OFF_SEASON', label: '시즌 외', mark: '◷', color: 'text-[#956000]' },
]
const SECONDARY = 'min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-ink hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue disabled:opacity-50'

/** 펼친 메뉴의 레시피 · 원가 · 판매 설정 (펼칠 때만 서버에서 읽는다) */
function MenuDetail({ menu, grouped, busy, onEdit, onSale, onDelete }) {
  const recipe = useRecipe(menu.id)
  const state = menuState(menu)
  return <>
    <div>
      <p className="text-label font-bold text-ink">레시피와 판매 설정{grouped && <span className="ml-1.5 text-woori-deep">· {menu.temperatures[0]}</span>}</p>
      <p className="mt-1 text-caption leading-relaxed text-ink-sub">{grouped && <>{won(Number(menu.price))}원 · {state.label} · </>}{SOURCE_LABEL[menu.source] ?? menu.source} · {menu.sizes.map(sizeLabel).join(' / ') || '사이즈 미지정'} · {menu.temperatures.join(' / ') || '온도 미지정'}{menu.seasonStartMonth ? ' · 시즌 ' + seasonText(menu) : ''}</p>
    </div>
    {menu.priceHistory.map((history) => <p key={history.changedAt} className="text-caption text-woori-deep">가격 변경 {history.changedAt.slice(0, 10)} · {won(Number(history.beforePrice))}원 → {won(Number(history.afterPrice))}원</p>)}
    {recipe.isPending ? <p className="text-caption text-ink-sub">레시피를 불러오고 있어요…</p>
      : recipe.error ? <p role="alert" className="text-caption text-danger">{recipe.error.message}</p>
        : <div className="flex flex-wrap gap-2">{recipe.data.items.length ? recipe.data.items.map((row) => <span key={row.recipeItemId} className="rounded-lg bg-white px-3 py-2 text-label text-ink">{row.itemName} <strong className="num">{won(Number(row.quantity))}{unitLabel(row.unit)}</strong>{row.appliesTo !== 'ALL' && <span className="ml-1 text-caption text-ink-sub">({row.appliesTo === 'DINE_IN' ? '매장' : '포장·배달'})</span>}</span>) : <p className="text-label text-ink-sub">등록된 레시피가 없어요. 레시피가 없으면 판매해도 재고가 차감되지 않아요.</p>}</div>}
    <MenuCostSummary menuId={menu.id} />
    <div className="flex flex-wrap gap-2 border-t border-line pt-3">
      <button type="button" onClick={() => onEdit(menu)} className={SECONDARY}>{grouped ? menu.temperatures[0] + ' 수정' : '메뉴 수정'}</button>
      <button type="button" disabled={busy} onClick={() => onSale(menu, menu.saleStatus === 'INACTIVE' ? 'ON_SALE' : 'INACTIVE')} className={SECONDARY}>{menu.saleStatus === 'INACTIVE' ? '판매 재개' : '판매 중지'}</button>
      {menu.saleStatus !== 'INACTIVE' && <button type="button" disabled={busy} onClick={() => onSale(menu, menu.saleStatus === 'SOLD_OUT' ? 'ON_SALE' : 'SOLD_OUT')} className={SECONDARY}>{menu.saleStatus === 'SOLD_OUT' ? '품절 해제' : '품절 표시'}</button>}
      <button type="button" onClick={() => onDelete(menu)} className="min-h-11 rounded-input px-3 text-label text-danger focus-visible:outline-2 focus-visible:outline-danger sm:ml-auto">{grouped ? menu.temperatures[0] + ' 삭제' : '메뉴 삭제'}</button>
    </div>
  </>
}

/** 메뉴 관리 (UF-15). 앱 메뉴 · 옵션 · 레시피 · 원가를 서버 API로 관리한다 */
/** 회원 · 세션 · 매장이 바뀌면 화면 상태(열린 수정 창 · 필터 · 펼친 메뉴)를 처음부터 다시 만든다 (다른 매장 메뉴 번호로 저장하지 않게) */
export default function MenuPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <MenuPageContent key={`${memberId}:${epoch}:${storeId}`} />
}

function MenuPageContent() {
  const query = useMenus()
  const categoriesQuery = useMenuCategories()
  const action = useMenuActions()
  const [view, setView] = useState('menus')
  const [group, setGroup] = useState('ALL')
  const [category, setCategory] = useState('ALL')
  const [status, setStatus] = useState('ALL')
  const [search, setSearch] = useState('')
  const [filtersOpen, setFiltersOpen] = useState(false)
  const [openId, setOpenId] = useState(null)
  const [editing, setEditing] = useState(null)     // { menu } 수정 · { menu: null } 추가
  const [saving, setSaving] = useState(false)
  const [deleting, setDeleting] = useState(null)
  const [error, setError] = useState('')
  const [deleteError, setDeleteError] = useState('')
  const categories = categoriesQuery.data ?? []
  const resetFilters = () => { setGroup('ALL'); setCategory('ALL'); setStatus('ALL'); setSearch('') }
  const filtered = group !== 'ALL' || category !== 'ALL' || status !== 'ALL' || Boolean(search.trim())
  const changeSale = async (menu, saleStatus) => {
    setError('')
    try {
      await action.mutateAsync((api, storeId) => api.changeSaleStatus(storeId, menu.id, saleStatus))
      toast(saleStatus === 'INACTIVE' ? '판매를 중지했어요.' : saleStatus === 'SOLD_OUT' ? '품절로 표시했어요.' : '판매 중으로 바꿨어요.')
    } catch (err) { setError(err.message) }
  }
  const menus = query.data?.filter((menu) => !menu.deletedAt) ?? []
  const visible = menus.filter((menu) => (group === 'ALL' || groupOf(categories, menu) === group)
    && (category === 'ALL' || menu.category?.toLowerCase() === category.toLowerCase())   // 카테고리 이름은 대소문자를 구분하지 않는다 (서버와 같다)
    && (status === 'ALL' || menuState(menu).code === status)
    && menu.name.toLowerCase().includes(search.trim().toLowerCase()))
  const unconnected = menus.filter((menu) => !menu.posConnected).length
  const noRecipe = menus.filter((menu) => !menu.hasRecipe).length
  const pending = query.isPending || categoriesQuery.isPending
  const failure = query.error ?? categoriesQuery.error

  return (
    <Screen title="메뉴" back={false} tab wide compact>
      <MenuTabs />
      <MenuRecommendSection />
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h2 className="text-h1 font-bold tracking-tight text-ink">메뉴 관리</h2>
          <p className="mt-1 hidden text-label text-ink-sub sm:block">판매 상태와 가격을 확인하고, 필요한 메뉴만 수정해요.</p>
        </div>
        <div className="flex shrink-0 flex-wrap justify-end gap-2">
          {/* 모두 연결돼 있어도 연결 바꾸기 · POS 새 메뉴 불러오기를 할 수 있게 항상 보여 준다 (#155) */}
          <Link to="/settings/integrations/pos-menus" className="inline-flex min-h-11 items-center rounded-input border border-line bg-white px-4 text-label font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">POS 메뉴 연결</Link>
          {view === 'menus' && <button type="button" disabled={pending || Boolean(failure)} onClick={() => { setEditing({ menu: null }); setSaving(false) }} className="inline-flex min-h-11 shrink-0 items-center gap-1.5 rounded-input bg-woori-deep px-4 text-label font-bold text-white hover:bg-woori-blue focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue disabled:opacity-50"><Plus size={18} aria-hidden="true" />메뉴 추가</button>}
        </div>
      </div>
      <div className="max-w-lg"><MenuViewControl label="메뉴 관리 보기" variant="underline" value={view} onChange={setView} items={[{ value: 'menus', label: '메뉴 목록' }, { value: 'options', label: '옵션 관리' }, { value: 'history', label: '메뉴 기록' }]} /></div>
      {pending ? <SkeletonCard lines={5} /> : failure ? <Card tone="warn"><p role="alert" className="text-label text-danger">{failure.message}</p><button type="button" onClick={() => { query.refetch(); categoriesQuery.refetch() }} className={SECONDARY}>다시 불러오기</button></Card> : <>
        {view === 'menus' && <>
          <div role="group" aria-label="판매 상태 빠른 필터" className="grid grid-cols-2 gap-2 sm:grid-cols-4 sm:gap-3">
            {STATUS_FILTERS.map((item) => <button key={item.code} type="button" aria-pressed={status === item.code} onClick={() => setStatus(status === item.code ? 'ALL' : item.code)} className={`flex min-w-0 flex-col gap-2 rounded-card border p-3 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue sm:px-4 ${status === item.code ? 'border-woori-deep bg-woori-tint' : 'border-line/60 bg-surface-muted hover:bg-woori-tint/50'}`}>
              <span className={`text-caption font-medium sm:text-label ${item.color}`}><span aria-hidden="true" className="mr-1">{item.mark}</span>{item.label}</span>
              <span className="num text-[24px] leading-none font-bold text-ink">{menus.filter((menu) => menuState(menu).code === item.code).length}<span className="ml-1 text-caption font-medium text-ink-sub">개</span></span>
            </button>)}
          </div>
          {(unconnected > 0 || noRecipe > 0) && <Card tone="line" gap="gap-2" pad="p-4">
            {noRecipe > 0 && <p className="text-label text-ink"><strong>레시피가 없는 메뉴 {noRecipe}개</strong> <span className="text-caption text-ink-sub">· 레시피가 없으면 팔려도 재고가 차감되지 않아요. 메뉴를 눌러 레시피를 등록해 주세요.</span></p>}
            {unconnected > 0 && <p className="text-label text-ink"><strong>POS에 연결되지 않은 메뉴 {unconnected}개</strong> <span className="text-caption text-ink-sub">· POS 메뉴와 연결해야 판매 분석과 재고 차감에 쓰여요. 앱 등록만으로 POS 판매가 시작되지는 않아요.</span> <Link to="/settings/integrations/pos-menus" className="text-caption font-bold text-woori-deep underline">POS 메뉴 연결하기</Link></p>}
          </Card>}
          <Card tone="line" gap="gap-4" pad="p-4">
            <label className="flex min-h-11 min-w-0 flex-1 items-center gap-2 rounded-input border border-line bg-white px-3 focus-within:ring-2 focus-within:ring-woori-blue">
              <Search size={18} aria-hidden="true" className="shrink-0 text-ink-sub" />
              <input aria-label="메뉴 검색" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="메뉴명 검색" className="h-11 w-full min-w-0 bg-transparent text-label text-ink outline-none placeholder:text-ink-sub" />
              {search && <button type="button" aria-label="검색어 지우기" onClick={() => setSearch('')} className="-mr-2 inline-flex size-11 shrink-0 items-center justify-center rounded-lg text-ink-sub focus-visible:outline-2 focus-visible:outline-woori-blue"><X size={17} aria-hidden="true" /></button>}
            </label>
            <button type="button" aria-expanded={filtersOpen} aria-controls="menu-list-filters" onClick={() => setFiltersOpen(!filtersOpen)} className="-my-2 flex min-h-11 items-center justify-between rounded-lg text-label font-medium text-ink focus-visible:outline-2 focus-visible:outline-woori-blue sm:hidden"><span>카테고리·상태 필터{(group !== 'ALL' || category !== 'ALL' || status !== 'ALL') && <span className="ml-2 text-caption font-bold text-woori-deep">적용 중</span>}</span><ChevronDown size={17} aria-hidden="true" className={filtersOpen ? 'rotate-180' : undefined} /></button>
            <div id="menu-list-filters" className={`${filtersOpen ? 'grid' : 'hidden'} grid-cols-2 items-end gap-3 sm:grid sm:grid-cols-[1fr_1fr] lg:grid-cols-[1.2fr_1fr_1fr_auto]`}>
              <div className="col-span-2 sm:col-span-1"><p className="mb-1.5 text-caption font-medium text-ink-sub">메뉴 분류</p><MenuViewControl label="메뉴 상위 분류" value={group} onChange={(value) => { setGroup(value); setCategory('ALL') }} items={GROUPS} /></div>
              <MenuSelect label="카테고리" value={category} onChange={(event) => setCategory(event.target.value)}><option value="ALL">전체 카테고리</option>{categories.filter((entry) => group === 'ALL' || entry.group === group).map((entry) => <option key={entry.name} value={entry.name}>{entry.name}</option>)}</MenuSelect>
              <MenuSelect label="판매 상태" value={status} onChange={(event) => setStatus(event.target.value)}><option value="ALL">전체 상태</option>{STATUS_FILTERS.map((item) => <option key={item.code} value={item.code}>{item.label}</option>)}</MenuSelect>
              <div className="col-span-2 sm:col-span-1"><CategoryCreator onAdded={(name) => { setGroup('ALL'); setCategory(name) }} /></div>
            </div>
            {group !== 'ALL' && categories.some((entry) => !entry.group) && <p className="text-caption text-ink-sub">상위 분류를 등록하지 않은 카테고리({categories.filter((entry) => !entry.group).map((entry) => entry.name).join(', ')})의 메뉴는 전체에서만 보여요. 같은 이름으로 카테고리를 등록하면 분류에 들어가요.</p>}
          </Card>
          <div className="flex min-h-11 flex-wrap items-center justify-between gap-2">
            <p role="status" className="text-label text-ink-sub">전체 {menus.length}개 중 <strong className="text-ink">{visible.length}개</strong> 표시</p>
            {filtered ? <button type="button" onClick={resetFilters} className="inline-flex min-h-11 items-center gap-1.5 rounded-lg px-2 text-label font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue"><RotateCcw size={15} aria-hidden="true" />필터 초기화</button> : <span className="text-caption text-ink-sub">메뉴명을 누르면 레시피와 원가를 볼 수 있어요.</span>}
          </div>
          {error && <p role="alert" className="rounded-input bg-danger-bg p-3 text-label text-danger">{error}</p>}
          <Card tone="line" gap="gap-0" pad="px-4 sm:px-5">
            <div className="hidden grid-cols-[minmax(0,2fr)_1fr_1fr_1fr_5rem] items-center gap-4 border-b border-line py-3 text-caption font-medium text-ink-sub md:grid"><span>메뉴명 · POS 연결</span><span>카테고리</span><span className="text-right">판매가</span><span className="text-center">판매 상태</span><span className="text-right">관리</span></div>
            <ul className="divide-y divide-line">{groupByTemperature(visible).map((g) => {
              // HOT · ICE 로만 다른 메뉴는 한 줄로 묶는다 (menuModel.groupByTemperature). 열면 온도별 데이터를 따로 보여 준다
              const grouped = g.members.length > 1
              const menu = g.members[0]
              const rowId = grouped ? g.key : menu.id
              const active = openId === rowId
              const states = g.members.map((entry) => ({ temp: entry.temperatures[0], ...menuState(entry) }))
              const sameState = states.every((entry) => entry.code === states[0].code)
              const prices = g.members.map((entry) => Number(entry.price))
              const priceText = Math.min(...prices) === Math.max(...prices) ? won(prices[0]) : won(Math.min(...prices)) + '~' + won(Math.max(...prices))
              return <li key={rowId} className="py-4">
                <div className="grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-3 gap-y-2 md:grid-cols-[minmax(0,2fr)_1fr_1fr_1fr_5rem] md:gap-4">
                  <button type="button" onClick={() => setOpenId(active ? null : rowId)} aria-expanded={active} aria-controls={'menu-detail-' + rowId} className="min-h-11 min-w-0 rounded-lg text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">
                    <span className="flex flex-wrap items-center gap-1.5 text-body font-bold text-ink">{g.name}{grouped && g.members.map((entry) => <Pill key={entry.id} tone="gray">{entry.temperatures[0]}</Pill>)}{g.members.some((entry) => isNewMenu(entry)) && <Pill tone="deep">NEW</Pill>}<ChevronDown size={16} className={`shrink-0 text-ink-sub motion-safe:transition-transform ${active ? 'rotate-180' : ''}`} aria-hidden="true" /></span>
                    <span className="mt-1 block text-caption text-ink-sub">{g.members.every((entry) => entry.posConnected) ? 'POS 연결됨' : g.members.some((entry) => entry.posConnected) ? 'POS 일부 연결' : 'POS 미연결'}{menu.seasonStartMonth ? ' · ' + seasonText(menu) : ''}{g.members.some((entry) => !entry.hasRecipe) && <span className="ml-1 font-bold text-warning">· 레시피 없음</span>}</span>
                  </button>
                  <span className="hidden text-label text-ink-sub md:block">{menu.category ?? '미분류'}</span>
                  <strong className="num text-right text-body text-ink">{priceText}<span className="ml-0.5 text-caption font-medium">원</span></strong>
                  <div className="flex flex-wrap items-center gap-2 md:justify-center">{sameState ? <Pill tone={states[0].tone}>{states[0].label}</Pill> : states.map((entry) => <Pill key={entry.temp} tone={entry.tone}>{entry.temp} {entry.label}</Pill>)}<span className="text-caption text-ink-sub md:hidden">{menu.category ?? '미분류'}</span></div>
                  <button type="button" aria-label={g.name + (grouped ? ' 온도별 수정' : ' 수정')} onClick={() => (grouped ? setOpenId(rowId) : setEditing({ menu }))} className="inline-flex min-h-11 items-center justify-center gap-1.5 justify-self-end rounded-lg border border-line px-3 text-label font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue"><Pencil size={14} aria-hidden="true" />수정</button>
                </div>
                {active && <div id={'menu-detail-' + rowId} className="mt-4 flex flex-col gap-4 rounded-input bg-surface-muted p-4">
                  {g.members.map((entry, index) => <div key={entry.id} className={`flex flex-col gap-4 ${index > 0 ? 'border-t border-line pt-4' : ''}`}><MenuDetail menu={entry} grouped={grouped} busy={action.isPending} onEdit={(target) => setEditing({ menu: target })} onSale={changeSale} onDelete={(target) => { setDeleting(target); setDeleteError('') }} /></div>)}
                </div>}
              </li>
            })}</ul>
            {!visible.length && <div role="status" className="flex flex-col items-center gap-3 py-10 text-center"><Search size={25} aria-hidden="true" className="text-ink-sub" /><p className="text-body font-bold text-ink">{menus.length ? '조건에 맞는 메뉴가 없어요' : '등록된 메뉴가 없어요'}</p><p className="text-label text-ink-sub">{menus.length ? '검색어나 카테고리, 판매 상태를 바꿔 보세요.' : '메뉴 추가를 누르거나 POS 메뉴를 불러와 주세요.'}</p>{filtered && <button type="button" onClick={resetFilters} className={SECONDARY}>필터 초기화</button>}</div>}
          </Card>
        </>}
        {view === 'options' && <MenuOptions menus={menus} />}
        {view === 'history' && <MenuHistory menus={query.data} onEdit={(menu) => setEditing({ menu })} />}
      </>}
      <Sheet open={Boolean(editing)} onOpenChange={(open) => { if (!open && !saving) setEditing(null) }} title={editing?.menu ? '메뉴 수정' : '메뉴 추가'} description="필수 항목을 입력하고, 레시피를 확인한 뒤 저장해 주세요.">
        {editing && <MenuForm key={editing.menu?.id ?? 'new'} initial={editing.menu} defaultCategory={category === 'ALL' ? '' : category} onBusyChange={setSaving} onSaved={() => { setEditing(null); setView('menus') }} onCancel={() => { if (!saving) setEditing(null) }} />}
      </Sheet>
      <Modal open={Boolean(deleting)} onOpenChange={(open) => { if (!open) setDeleting(null) }} title="메뉴를 삭제할까요?" description={(deleting?.name ?? '') + ' 메뉴를 메뉴 기록으로 옮겨요. 지난 판매 기록과 POS 연결은 그대로 남고, 메뉴 기록에서 복구할 수 있어요.'} confirmLabel="메뉴 삭제" tone="danger" confirmLoading={action.isPending} onConfirm={async () => {
        try { await action.mutateAsync((api, storeId) => api.deleteMenu(storeId, deleting.id)); setDeleting(null); toast('메뉴 기록으로 옮겼어요. 언제든 복구할 수 있어요.') }
        catch (err) { setDeleteError(err.message) }
      }}>{deleteError && <p role="alert" className="text-label text-danger">{deleteError}</p>}</Modal>
    </Screen>
  )
}
