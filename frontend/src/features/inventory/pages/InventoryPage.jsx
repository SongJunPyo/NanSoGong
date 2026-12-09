import { useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { DropdownMenu } from 'radix-ui'
import { ChevronDown, EllipsisVertical, Package, Search, X } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import StockLevelBar from '@/features/inventory/components/StockLevelBar'
import InventoryTabs from '@/features/inventory/components/InventoryTabs'
import InventoryHeader from '@/features/inventory/components/InventoryHeader'
import ReorderBasisTip from '@/features/inventory/components/ReorderBasisTip'
import ShortageOverview from '@/features/inventory/components/ShortageOverview'
import { useDeactivateInventoryItem, useReactivateInventoryItem, useStockSummaries } from '@/features/inventory/queries'
import { useOpenSuggestionByItem } from '@/features/purchase/suggestionQueries'
import {
  STOCK_STATUS, STOCK_TABS, baseText, compareCategory, formatStockTime, incomingText, inventoryItemEmoji, policyAction, sortByStatus, statusHint, stockQtyParts, rowThresholdText,
} from '@/features/inventory/display'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useIsDesktop } from '@/hooks/useViewport'
import { Button } from '@/components/ui/button'
import { EmptyState } from '@/components/ui/empty-state'
import { Modal } from '@/components/ui/modal'
import { Sheet } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'

/*
 * 21 재고 (UF-10) — 재고 카드 설계안 (인간공학 · HCI)
 *   목표: 카드 한 장을 1초 안에 읽고, 엄지 한 번으로 다음 행동
 *   ① 무엇 · 상태 → ② 얼마나(가장 큰 글자) → ③ 왜(부족 · 확인 필요 등) · 언제 기준 → ④ 기준 대비 막대 → ⑤ 다음 행동 하나
 *   색은 막대와 뱃지 두 곳에만, 뱃지는 글자 + 기호(● ◐ ? – ○)로 색 없이도 구분
 *   보조 글자는 #4B5563 (흰 바탕 대비 약 7.6:1, WCAG AA 4.5:1 이상)
 *
 * 데이터: 서버 재고 현황(GET /inventory-items/stocks)을 한 번에 읽고 탭 · 검색 · 상태 순 정렬은 화면에서 한다 (#178 정할 것 2 · 3 · 9).
 *   수량 · 상태 · 입고 예정은 서버 값 그대로. 입고 예정은 막대(StockLevelBar, 막대를 못 그리면 글자)로 보여 준다.
 *   소진 예상일은 서버가 주지만 쓰지 않고, 소비기한은 서버에 없어서 보여 주지 않는다.
 */
const SUB = 'text-[#4B5563]'
const NO_CATEGORY = '분류 없음'

const hideFinishedDessertUsage = (row) => row.status === 'NO_THRESHOLD' && row.policy?.reason === 'NO_USAGE'
  && String(row.category ?? '').replace(/\s+/g, '') === '디저트완제품'

/** 상태별 다음 행동 하나. 부족의 'AI 발주안 보기'는 발주 추천이 목업이라 숨긴다 (#178 정할 것 7, #162 때 연결) */
function primaryAction(row) {
  if (row.status === 'CHECK_NEEDED') return { to: `/inventory/adjust?item=${row.itemId}`, label: '실사로 수량 맞추기' }
  // 초기 재고 입력은 품목 상세에서 시작한다 (#178 정할 것 5)
  if (row.status === 'NOT_INITIALIZED') return { to: `/inventory/items/${row.itemId}/initial-stock`, label: '초기 재고 입력하러 가기' }
  if (hideFinishedDessertUsage(row)) return null
  return policyAction(row)   // 기준 산정 전: 레시피 · 공급처 · 배송 기간을 채우러
}

/** ③ 왜 — 부족이면 기준, 그 밖에는 상태 설명 */
function reasonText(row) {
  if (hideFinishedDessertUsage(row)) return ''
  if (row.status === 'SHORTAGE' && row.reorderPoint !== null && row.reorderPoint !== undefined) {
    return `검토 기준 ${rowThresholdText(row.reorderPoint, row)} 이하`
  }
  return statusHint(row)
}

/** 기준 대비 막대를 그릴 수 있는지 (StockLevelBar 와 같은 조건) */
const hasBar = (row) => Number(row.targetQty) > 0 && row.estimatedQty !== null && row.estimatedQty !== undefined

/** 목표가 며칠 치인지: ' (3일 치)' — 배송 기간 + 주문 주기. 근거에 없으면 빈 글자 */
const targetDaysText = (row) => {
  const lead = row.policy?.leadTimeDays
  const cycle = row.policy?.reviewDays
  return Number.isInteger(lead) && Number.isInteger(cycle) ? ` (${lead + cycle}일 치)` : ''
}

/** 웹 표 ⓘ 에 근거와 함께 보여 줄 줄 — 표에서 뺀 이유 · 목표 · 재고 계산 시각 */
/** 검토 기준 값이 있는 줄만 ⓘ 를 단다 (없으면 ⓘ 내용이 옆의 이유 글자와 같다) */
const hasReorderPoint = (row) => row.reorderPoint !== null && row.reorderPoint !== undefined

const tipExtra = (row) => [
  { label: '이유', value: reasonText(row) },
  { label: '목표', value: row.targetQty !== null && row.targetQty !== undefined ? `${rowThresholdText(row.targetQty, row)}${targetDaysText(row)}` : '' },
  { label: '재고 계산', value: baseText(row) },
]

/**
 * 부족 품목에 열린 발주 추천이 있으면 '추천 대기 중' 칩 (#584). 누르면 그 추천안 화면(24-1)
 *   재고 목록에는 발주 버튼을 두지 않는다: 부족 품목을 누르면 품목 상세에서 [발주 추천 받기]로 시작한다
 */
function PendingChip({ suggestionId }) {
  if (!suggestionId) return null
  return (
    <Link
      to={`/orders/recommendation/${suggestionId}`}
      className="relative z-10 inline-flex h-8 shrink-0 items-center rounded-chip bg-woori-tint px-2.5 text-caption font-bold text-woori-deep hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue"
    >
      추천 대기 중 ›
    </Link>
  )
}

/** 직접 지정한 기준이면 '직접' 표시 (#327) */
function ManualMark({ row }) {
  if (row.reorderMode !== 'MANUAL') return null
  return <span className="shrink-0 rounded bg-woori-tint px-1.5 py-0.5 text-[11px] font-bold text-woori-deep">직접</span>
}

const matchesName = (row, keyword) => !keyword || row.name.toLowerCase().includes(keyword.toLowerCase())

/** 분류(서버 칸 그대로)별 묶음. 등록 화면 분류 순 → 그 밖 분류 → 기타 → 분류 없음 (compareCategory). 묶음 안은 상태 순 → 이름 순 */
function groupByCategory(rows) {
  const names = [...new Set(rows.map((row) => row.category || NO_CATEGORY))].sort((a, b) => compareCategory(a, b, NO_CATEGORY))
  return names.map((name) => ({ name, items: rows.filter((row) => (row.category || NO_CATEGORY) === name) }))
}

export default function InventoryPage() {
  const [params] = useSearchParams()
  const storeId = useStoreSelection((s) => s.storeId)
  const [showInactive, setShowInactive] = useState(false) // 사용 중지 품목 보기 (#178 정할 것 6)
  const stocks = useStockSummaries({ active: !showInactive })
  const deactivate = useDeactivateInventoryItem()
  const reactivate = useReactivateInventoryItem()
  const desktop = useIsDesktop()
  const [tab, setTab] = useState(() => STOCK_TABS.find((entry) => entry.statuses?.includes(params.get('status')))?.key ?? 'all')
  const [searching, setSearching] = useState(false)
  const [query, setQuery] = useState('')
  const [closed, setClosed] = useState([]) // 접은 분류
  const [deactivating, setDeactivating] = useState(null) // 사용 중지 확인 창
  const openSuggestions = useOpenSuggestionByItem() // 부족 품목의 '추천 대기 중' 칩

  const keyword = query.trim()
  const rows = sortByStatus(stocks.data?.content)
  const tabStatuses = (key) => STOCK_TABS.find((t) => t.key === key)?.statuses ?? []
  const inTab = (row, key) => tabStatuses(key).length === 0 || tabStatuses(key).includes(row.status)
  const count = (key) => rows.filter((row) => inTab(row, key)).length
  const shown = rows.filter((row) => (showInactive || inTab(row, tab)) && matchesName(row, keyword))
  const groups = groupByCategory(shown)
  const toggleGroup = (name) => setClosed((list) => (list.includes(name) ? list.filter((x) => x !== name) : [...list, name]))

  // 사용 중지 = 확인 창 → 바로 서버 요청. 되돌리기는 '사용 중지 품목 보기'의 [다시 사용]
  const confirmDeactivate = () => {
    const row = deactivating
    setDeactivating(null)
    deactivate.mutate(row.itemId, {
      onSuccess: () => toast(`${row.name} 사용을 중지했어요`),
      onError: (err) => toast(err.message, { tone: 'error' }),
    })
  }

  // 다시 사용 = 되돌릴 수 있는 행동이라 확인 창 없이 바로. 같은 이름의 사용 중 품목이 있으면 서버 문구(409) 그대로
  const reactivateRow = (row) =>
    reactivate.mutate(row.itemId, {
      onSuccess: () => toast(`${row.name}을 다시 사용해요`),
      onError: (err) => toast(err.message, { tone: 'error' }),
    })
  const reactivatingId = reactivate.isPending ? reactivate.variables : null

  let body
  if (!storeId) {
    body = <EmptyState kind="locked" compact title="매장을 먼저 선택해 주세요" />
  } else if (stocks.isPending) {
    body = <p role="status" className={`py-10 text-center text-label ${SUB}`}>재고를 불러오는 중이에요</p>
  } else if (stocks.isError) {
    body = (
      <EmptyState
        kind="error"
        compact
        title="재고를 불러오지 못했어요"
        description={stocks.error.message}
        action={<Button onClick={() => stocks.refetch()}>다시 불러오기</Button>}
      />
    )
  } else if (shown.length === 0) {
    body = keyword ? (
      <EmptyState kind="no-results" compact title={`'${keyword}' 품목이 없어요`} description="이름을 다시 확인해 주세요." />
    ) : rows.length === 0 ? (
      showInactive
        ? <EmptyState kind="done" compact title="사용 중지한 품목이 없어요" />
        : <EmptyState kind="first" compact title="아직 등록한 품목이 없어요" description="품목을 추가하고 초기 재고를 입력해 주세요." />
    ) : (
      <EmptyState kind="done" compact title="여기에 해당하는 품목이 없어요" />
    )
  } else if (desktop) {
    body = (
      <InventoryTable groups={groups} closed={closed} onToggle={toggleGroup} onDeactivate={setDeactivating} onReactivate={reactivateRow} reactivatingId={reactivatingId} openSuggestions={openSuggestions} inactive={showInactive} />
    )
  } else {
    body = groups.map((g) => (
      <section key={g.name} aria-label={g.name} className="flex flex-col gap-3">
        <GroupHead group={g} open={!closed.includes(g.name)} onToggle={() => toggleGroup(g.name)} />
        {!closed.includes(g.name) && (
          <ul className="flex flex-col gap-3">
            {g.items.map((row) => (
              <li key={row.itemId}>
                <ItemCard row={row} onDeactivate={() => setDeactivating(row)} onReactivate={() => reactivateRow(row)} reactivating={reactivatingId === row.itemId} suggestionId={openSuggestions.get(row.itemId)} inactive={showInactive} />
              </li>
            ))}
          </ul>
        )}
      </section>
    ))
  }

  return (
    <Screen title="재고" back={false} tab wide compact>
      <InventoryTabs />
      {/* 메뉴 화면과 같은 제목 줄 — 품목 추가는 목록 맨 아래 대신 여기 하나만 */}
      <InventoryHeader
        title={showInactive ? '사용 중지 품목' : '재고 관리'}
        description="추정 재고와 부족 품목을 확인하고, 실제와 다르면 실사로 맞춰요."
        action={showInactive ? undefined : { to: '/inventory/items/new/edit', label: '품목 추가' }}
        demo={false}
      />
      {/* 부족 재고 한 줄 요약 + [AI 발주 추천] (사용 중 품목을 다 읽었을 때만) */}
      {!showInactive && stocks.isSuccess && rows.length > 0 && <ShortageOverview rows={rows.filter((row) => row.status === 'SHORTAGE')} />}
      <div className="flex flex-col gap-4">
        {/* 상태 칩 + 검색 (돋보기를 누르면 검색 칸) */}
        {searching ? (
          <div className="flex items-center gap-2">
            <input
              autoFocus
              aria-label="품목 검색"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="품목 이름"
              className="h-11 min-w-0 flex-1 rounded-input bg-surface-muted px-4 text-body text-ink outline-none placeholder:text-ink-mute focus:ring-2 focus:ring-woori-blue"
            />
            <button
              type="button"
              aria-label="검색 닫기"
              onClick={() => {
                setSearching(false)
                setQuery('')
              }}
              className="inline-flex size-11 items-center justify-center rounded-lg text-ink-sub hover:bg-surface-muted"
            >
              <X size={20} />
            </button>
          </div>
        ) : (
          <div className="flex items-center gap-1.5">
            {/* 좁은 화면에서는 옆으로 밀어 보는 칩 — 오른쪽 흐림으로 더 있다는 단서를 준다 */}
            <div className="relative min-w-0 flex-1">
              {showInactive ? (
                <button
                  type="button"
                  onClick={() => setShowInactive(false)}
                  className="min-h-11 rounded-chip bg-surface-muted px-4 text-label font-medium text-woori-deep"
                >
                  ← 사용 중 품목으로
                </button>
              ) : (
                <div role="group" aria-label="재고 상태" className="flex gap-1 overflow-x-auto pr-6 [scrollbar-width:none] sm:pr-0">
                  {STOCK_TABS.map((t) => {
                    const on = tab === t.key
                    return (
                      <button
                        key={t.key}
                        type="button"
                        aria-pressed={on}
                        onClick={() => setTab(t.key)}
                        className={`min-h-8 shrink-0 rounded-chip px-2.5 text-[12px] ${
                          on ? 'bg-woori-deep font-bold text-white' : `bg-surface-muted font-medium ${SUB}`
                        }`}
                      >
                        {t.label} {stocks.isSuccess && <span className="num">{count(t.key)}</span>}
                      </button>
                    )
                  })}
                </div>
              )}
              <span aria-hidden="true" className="pointer-events-none absolute inset-y-0 right-0 w-8 bg-gradient-to-l from-white to-transparent sm:hidden" />
            </div>
            <button
              type="button"
              aria-label="품목 검색"
              onClick={() => setSearching(true)}
              className="inline-flex size-11 shrink-0 items-center justify-center rounded-lg text-ink-sub hover:bg-surface-muted"
            >
              <Search size={20} />
            </button>
          </div>
        )}

        {/* 시스템 상태 — 추정값을 언제 불러왔는지 */}
        {stocks.isSuccess && (
          <p className={`-mt-1 text-[12px] ${SUB}`}>추정 재고 · {formatStockTime(new Date(stocks.dataUpdatedAt).toISOString())} 불러옴</p>
        )}

        {body}

        {!showInactive && stocks.isSuccess && (
          <button
            type="button"
            onClick={() => setShowInactive(true)}
            className={`mx-auto min-h-11 rounded-lg px-4 text-label underline underline-offset-4 ${SUB} hover:text-ink`}
          >
            사용 중지 품목 보기
          </button>
        )}
      </div>

      <Modal
        open={Boolean(deactivating)}
        onOpenChange={(open) => !open && setDeactivating(null)}
        title="품목 사용을 중지할까요?"
        description={`${deactivating?.name ?? ''}을 재고 목록에서 빼요. '사용 중지 품목 보기'에서 다시 사용으로 바꿀 수 있어요.`}
        confirmLabel="사용 중지"
        tone="danger"
        onConfirm={confirmDeactivate}
      />
    </Screen>
  )
}

/** 분류 제목 — 누르면 접고 펼친다 */
function GroupHead({ group, open, onToggle }) {
  const shortage = group.items.filter((row) => row.status === 'SHORTAGE').length
  return (
    <button
      type="button"
      onClick={onToggle}
      aria-expanded={open}
      className="flex min-h-11 items-center gap-2 rounded-lg text-left focus-visible:outline-2 focus-visible:outline-woori-blue"
    >
      <span aria-hidden="true" className="h-5 w-1 rounded-full bg-woori-blue" />
      <span className="text-body font-bold text-ink">{group.name}</span>
      <span className={`text-caption ${SUB}`}>{group.items.length}개</span>
      <span aria-hidden="true" className="h-px flex-1 bg-line" />
      {shortage > 0 && (
        <span className={`rounded-md px-1.5 py-0.5 text-[12px] font-bold ${STOCK_STATUS.SHORTAGE.badge}`}>
          {STOCK_STATUS.SHORTAGE.mark} 부족 {shortage}
        </span>
      )}
      <ChevronDown size={18} aria-hidden="true" className={`text-ink-sub transition-transform ${open ? 'rotate-180' : ''}`} />
    </button>
  )
}

/** 상태 뱃지 — 글자 + 기호 */
function StateBadge({ status }) {
  const s = STOCK_STATUS[status]
  if (!s) return null
  return (
    <span className={`inline-flex shrink-0 items-center gap-1 rounded-md px-2 py-1 text-[13px] leading-none font-bold ${s.badge}`}>
      <span aria-hidden="true">{s.mark}</span>
      {s.label}
    </span>
  )
}

/** 남은 양 — 핵심 단위 하나 (ml · g 은 구매 단위, 개는 개) */
function QtyText({ row, size = 'card' }) {
  const parts = stockQtyParts(row)
  if (!parts) return <span className={size === 'card' ? 'text-[20px] font-bold text-ink-sub' : `text-label ${SUB}`}>수량 모름</span>
  return (
    <>
      {parts.main}
      {parts.sub && <span className={`ml-1 font-medium ${size === 'card' ? 'text-[14px]' : 'text-[12px]'} ${SUB}`}>{parts.sub}</span>}
    </>
  )
}

/** 앱: 재고 카드 — 숫자 간격은 관련 정보 4px(gap-1) / 묶음 사이 12px(gap-3) */
function ItemCard({ row, onDeactivate, onReactivate, reactivating, suggestionId, inactive }) {
  const action = inactive ? null : primaryAction(row)
  // 부족인데 막대가 있으면 막대 아래 '검토 기준'과 겹치므로 이유 줄을 생략한다
  const hasBar = row.targetQty !== null && row.targetQty !== undefined && row.estimatedQty !== null
  const reason = row.status === 'SHORTAGE' && hasBar ? '' : reasonText(row)

  return (
    <div className="relative flex flex-col gap-3 rounded-card border border-line/60 bg-surface-muted p-4 sm:p-5">
      {/* ① 무엇 · 상태 */}
      <div className="flex items-center gap-2">
        <span aria-hidden="true" className="grid size-5 shrink-0 place-items-center text-[18px] leading-none">
          {inventoryItemEmoji(row.name) ?? <Package size={18} strokeWidth={1.6} className="text-ink-sub" />}
        </span>
        <Link
          to={`/inventory/items/${row.itemId}`}
          className="min-w-0 flex-1 truncate text-[16px] font-bold text-ink after:absolute after:inset-0 after:rounded-card focus-visible:outline-none focus-visible:after:outline-2 focus-visible:after:outline-woori-blue"
        >
          {row.name}
        </Link>
        <StateBadge status={row.status} />
        {!inactive && <MoreMenu row={row} onDeactivate={onDeactivate} />}
      </div>

      {/* ② 얼마나 + ③ 왜 · 언제 기준 (붙여서 4px). 열린 추천이 있는 부족 품목은 오른쪽(상태 · ⋮ 아래 빈자리)에 '추천 대기 중' */}
      <div className="flex items-start gap-3">
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <p className="num text-[24px] leading-tight font-bold text-ink">
            <QtyText row={row} />
          </p>
          {!hideFinishedDessertUsage(row) && <div className={`flex items-center gap-1 text-[13px] ${SUB}`}>
            <span className="min-w-0">{reason || `검토 기준 ${rowThresholdText(row.reorderPoint, row)}`}</span>
            <ManualMark row={row} />
            {/* 카드 전체가 링크라 그 위로 올려야 ⓘ 를 누를 수 있다. 검토 기준이 없으면 이유가 이미 글자로 보여 ⓘ 를 두지 않는다 */}
            {hasReorderPoint(row) && (
              <span className="relative z-10">
                <ReorderBasisTip row={row} />
              </span>
            )}
          </div>}
          <p className={`text-[12px] ${SUB}`}>{[!hasBar && incomingText(row), baseText(row)].filter(Boolean).join(' · ')}</p>
        </div>
        {!inactive && row.status === 'SHORTAGE' && <PendingChip suggestionId={suggestionId} />}
      </div>

      {/* ④ 기준 대비 위치 */}
      <StockLevelBar row={row} />

      {/* ⑤ 다음 행동 하나 — 카드 폭 전체 · 48px */}
      {action && (
        <Link
          to={action.to}
          className="relative z-10 inline-flex min-h-12 w-full items-center justify-center rounded-input border border-woori-deep px-4 text-label font-bold text-woori-deep transition-transform duration-100 hover:bg-woori-tint active:scale-[0.98]"
        >
          {action.label}
        </Link>
      )}
      {inactive && <ReactivateButton name={row.name} onClick={onReactivate} pending={reactivating} className="relative z-10 min-h-12 w-full" />}
    </div>
  )
}

/** 사용 중지 품목을 다시 사용 — 앱 카드는 폭 전체, 웹 표는 행동 칸 */
function ReactivateButton({ name, onClick, pending, className = '' }) {
  return (
    <button
      type="button"
      aria-label={`${name} 다시 사용`}
      onClick={onClick}
      disabled={pending}
      className={`inline-flex items-center justify-center rounded-input border border-woori-deep px-4 text-label font-bold text-woori-deep hover:bg-woori-tint disabled:opacity-50 ${className}`}
    >
      {pending ? '바꾸는 중' : '다시 사용'}
    </button>
  )
}

/** ⋮ 추가 행동 — 앱은 바텀시트, 웹은 드롭다운. 사용 중지는 맨 아래(엄지가 덜 닿는 곳) */
function MoreMenu({ row, onDeactivate }) {
  const desktop = useIsDesktop()
  const navigate = useNavigate()
  const [open, setOpen] = useState(false)
  // '상세 보기'는 카드를 누르는 것과 같아서 뺐다 (힉의 법칙: 선택지 줄이기)
  const entries = [
    ['수정', `/inventory/items/${row.itemId}/edit`],
    ['실사 등록', `/inventory/adjust?item=${row.itemId}`],
    ['폐기 · 손실 등록', `/inventory/adjust/discard?item=${row.itemId}`],
  ]
  const trigger =
    'relative z-10 -my-2 -mr-2 inline-flex size-11 shrink-0 items-center justify-center rounded-lg text-ink-sub hover:bg-surface-muted hover:text-ink focus-visible:outline-2 focus-visible:outline-woori-blue'

  if (desktop) {
    return (
      <DropdownMenu.Root>
        <DropdownMenu.Trigger aria-label={`${row.name} 더 보기`} className={trigger}>
          <EllipsisVertical size={18} />
        </DropdownMenu.Trigger>
        <DropdownMenu.Portal>
          <DropdownMenu.Content align="end" sideOffset={4} className="animate-fade-in z-50 min-w-[140px] rounded-input border border-line bg-white p-1 shadow-lg">
            {entries.map(([label, to]) => (
              <DropdownMenu.Item
                key={label}
                onSelect={() => navigate(to)}
                className="cursor-pointer rounded-lg px-3 py-2.5 text-label text-ink outline-none data-[highlighted]:bg-surface-muted"
              >
                {label}
              </DropdownMenu.Item>
            ))}
            <DropdownMenu.Separator className="my-1 h-px bg-line" />
            <DropdownMenu.Item
              onSelect={onDeactivate}
              className="cursor-pointer rounded-lg px-3 py-2.5 text-label font-medium text-danger outline-none data-[highlighted]:bg-danger-bg"
            >
              사용 중지
            </DropdownMenu.Item>
          </DropdownMenu.Content>
        </DropdownMenu.Portal>
      </DropdownMenu.Root>
    )
  }

  return (
    <>
      <button type="button" aria-label={`${row.name} 더 보기`} onClick={() => setOpen(true)} className={trigger}>
        <EllipsisVertical size={20} />
      </button>
      <Sheet open={open} onOpenChange={setOpen} title={row.name}>
        <div className="flex flex-col gap-2">
          {entries.map(([label, to]) => (
            <button
              key={label}
              type="button"
              onClick={() => {
                setOpen(false)
                navigate(to)
              }}
              className="min-h-12 rounded-input bg-surface-muted px-4 text-left text-body font-medium text-ink active:bg-line"
            >
              {label}
            </button>
          ))}
          <button
            type="button"
            onClick={() => {
              setOpen(false)
              onDeactivate()
            }}
            className="mt-2 min-h-12 rounded-input px-4 text-left text-body font-medium text-danger active:bg-danger-bg"
          >
            사용 중지
          </button>
        </div>
      </Sheet>
    </>
  )
}

/**
 * 웹: 표 하나 = 품목 · 상태 · 남은 양 · 막대(+ ⓘ) · 행동. 분류는 표 안의 묶음 줄로
 *   (분류마다 표를 따로 그리면 열 위치가 표마다 달라 위아래 비교가 안 된다 → 열 너비 고정 · 머리줄 한 번)
 *   이유 · 목표 · 재고 계산 시각은 표 칸에서 잘려서 막대 옆 ⓘ 말풍선으로 옮겼다. 열린 추천이 있는 부족 품목은 ⋮ 왼쪽에 '추천 대기 중'
 */
function InventoryTable({ groups, closed, onToggle, onDeactivate, onReactivate, reactivatingId, openSuggestions, inactive }) {
  return (
    <div className="overflow-hidden rounded-card border border-line">
      <table className="w-full table-fixed text-left">
        <colgroup>
          <col className="w-[22%]" />
          <col className="w-32" />
          <col className="w-40" />
          <col />
          <col className="w-48" />
          <col className="w-14" />
        </colgroup>
        <thead className={`bg-surface-muted text-caption ${SUB}`}>
          <tr>
            <th className="px-4 py-2.5 font-medium">품목</th>
            <th className="py-2.5 font-medium">상태</th>
            <th className="py-2.5 pr-4 text-right font-medium">추정 재고</th>
            <th className="py-2.5 pr-6 font-medium">기준 대비</th>
            <th className="py-2.5 font-medium">
              <span className="sr-only">행동</span>
            </th>
            <th />
          </tr>
        </thead>
        {groups.map((g) => {
          const open = !closed.includes(g.name)
          return (
            <tbody key={g.name}>
              <tr className="border-t border-line bg-white">
                <td colSpan={6} className="px-4 pt-2">
                  <GroupHead group={g} open={open} onToggle={() => onToggle(g.name)} />
                </td>
              </tr>
              {open &&
                g.items.map((row) => {
                  const action = inactive ? null : primaryAction(row)
                  return (
                    <tr key={row.itemId} className="border-t border-line/60 hover:bg-surface-muted/60">
                      <td className="truncate px-4 py-3">
                        <Link to={`/inventory/items/${row.itemId}`} className="text-body font-bold text-ink hover:text-woori-blue">
                          {row.name}
                        </Link>
                      </td>
                      <td className="py-3">
                        <StateBadge status={row.status} />
                      </td>
                      <td className="num py-3 pr-4 text-right text-[18px] font-bold text-ink">
                        <QtyText row={row} size="table" />
                      </td>
                      <td className="py-3 pr-6">
                        {/* 막대 옆 ⓘ 하나로 이유 · 목표 · 근거를 본다. 막대를 못 그리면 그 자리에 짧은 이유 */}
                        <div className="flex min-w-0 items-center gap-2">
                          {hasBar(row) ? (
                            <StockLevelBar row={row} className="min-w-0 flex-1" />
                          ) : (
                            <p className={`min-w-0 flex-1 truncate text-label ${SUB}`}>{[reasonText(row), incomingText(row)].filter(Boolean).join(' · ') || '—'}</p>
                          )}
                          <ManualMark row={row} />
                          {hasReorderPoint(row) && <ReorderBasisTip row={row} extra={tipExtra(row)} />}
                        </div>
                      </td>
                      <td className="py-3 pr-2 text-right">
                        {!inactive && row.status === 'SHORTAGE' && <PendingChip suggestionId={openSuggestions.get(row.itemId)} />}
                        {action && (
                          <Link
                            to={action.to}
                            className="inline-flex h-10 max-w-full items-center truncate rounded-lg border border-woori-deep px-3 text-caption font-bold text-woori-deep hover:bg-woori-tint"
                          >
                            {action.label}
                          </Link>
                        )}
                        {inactive && (
                          <ReactivateButton name={row.name} onClick={() => onReactivate(row)} pending={reactivatingId === row.itemId} className="h-10" />
                        )}
                      </td>
                      <td className="py-3 pr-3 text-right">{!inactive && <MoreMenu row={row} onDeactivate={() => onDeactivate(row)} />}</td>
                    </tr>
                  )
                })}
            </tbody>
          )
        })}
      </table>
    </div>
  )
}
