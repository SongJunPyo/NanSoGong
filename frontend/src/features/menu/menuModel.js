// 서버 메뉴 API 응답(MenuResponse · RecipeResponse · MenuCostResponse · MenuAnalysisResponse)을 화면에 맞게 바꾸는 순수 함수.
// 상태 코드 → 한글 표시, 입력 검증, 요청 본문 만들기. 서버가 다시 검증하므로 여기 검사는 빨리 알려 주는 용도다.
import { won } from '../../lib/format.js'

export const GROUPS = [{ value: 'ALL', label: '전체' }, { value: 'DRINK', label: '음료' }, { value: 'FOOD', label: '푸드' }]
export const SIZES = [{ value: 'SMALL', label: 'Small' }, { value: 'REGULAR', label: 'Regular' }, { value: 'LARGE', label: 'Large' }]
export const TEMPERATURES = ['HOT', 'ICE']
export const UNIT_LABEL = { G: 'g', ML: 'ml', EA: '개' }
export const APPLIES_TO = [{ value: 'ALL', label: '모든 주문' }, { value: 'DINE_IN', label: '매장 주문만' }, { value: 'TAKEOUT_DELIVERY', label: '포장·배달만' }]
export const SOURCE_LABEL = { POS: 'POS에서 불러온 메뉴', MANUAL: '직접 등록한 메뉴', AI_SUGGESTED: 'AI 추천으로 추가한 메뉴' }
export const EXCLUDED_REASON_LABEL = {
  DELETED: '삭제된 메뉴의 판매',
  NOT_ON_SALE: '판매 중지 메뉴',
  OFF_SEASON: '시즌 판매 기간 밖',
  NOT_RECEIVED: '판매 자료를 다 받지 못함',
  RECENTLY_LAUNCHED: '출시 직후 (첫 판매 후 14일)',
  NO_PREVIOUS_SALES: '비교 기간 판매 없음',
}
/** AI 레시피 초안 진행 상태 → 안내 (메뉴 · 옵션 폼이 같이 쓴다) */
export const RECIPE_DRAFT_STATUS = {
  STARTING: 'AI 레시피 초안을 요청하고 있어요…',
  PENDING: 'AI 작업을 접수했어요. 곧 시작해요…',
  RUNNING: 'AI가 매장 재료로 레시피 초안을 만들고 있어요…',
  WAITING_AUTH: 'AI 작업이 확인을 기다리고 있어요.',
}

/** AI 작업 실패 코드(ai_job.error_code) → 사장님 안내 (서버 · Python 계약의 코드. 모르는 코드는 일반 안내) */
export const AI_FAILURE_MESSAGE = {
  INSUFFICIENT_DATA: '재고 품목이 3개보다 적어서 초안을 만들 수 없어요. 재고에서 품목을 먼저 등록해 주세요.',
  VALIDATION_FAILED: '매장 품목에 맞는 초안을 만들지 못했어요. 다시 시도하거나 재료를 직접 입력해 주세요.',
  GENERATION_FAILED: 'AI가 초안을 만들지 못했어요. 다시 시도하거나 재료를 직접 입력해 주세요.',
  TIMED_OUT: 'AI 응답이 늦어 작업을 멈췄어요. 잠시 후 다시 시도해 주세요.',
  AI_SERVICE_NOT_CONFIGURED: 'AI 서비스가 아직 설정되지 않았어요. 재료를 직접 입력해 주세요.',
  AI_SERVICE_UNAVAILABLE: 'AI 서비스에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.',
  BASE_MENU_NOT_FOUND: '옵션이 붙은 기본 메뉴를 찾지 못했어요. 기본 메뉴를 먼저 확인해 주세요.',   // 옵션 초안 (#220)
}
export const aiFailureMessage = (code) => AI_FAILURE_MESSAGE[code] ?? '초안을 만들지 못했어요. 잠시 후 다시 시도하거나 재료를 직접 입력해 주세요.'

/** AI 신메뉴 추천 작업 실패 코드 → 안내 (레시피 초안 문구와 따로 둔다) */
export const NEW_MENU_FAILURE_MESSAGE = {
  INSUFFICIENT_DATA: '재고 품목이 3개보다 적어서 신메뉴를 추천할 수 없어요. 재고에서 품목을 먼저 등록해 주세요.',
  VALIDATION_FAILED: '매장 품목에 맞는 신메뉴를 고르지 못했어요. 다른 키워드를 고르거나 "선택 안 함"으로 다시 추천받아 주세요.',
  GENERATION_FAILED: 'AI가 신메뉴를 추천하지 못했어요. 잠시 후 다시 추천받아 주세요.',
  // 요청사항(focus)을 AI가 쓸 수 없다고 판단함. 같은 글로 다시 해도 결과가 같아서 "다시 시도" 대신 글을 고쳐 적게 안내한다
  FOCUS_OFF_TOPIC: '요청사항을 신메뉴 추천에 쓰기 어려워요. 맛 · 재료 · 분위기 같은 메뉴 방향만 적어 다시 추천받아 주세요.',
  FOCUS_UNKNOWN_ITEM: '요청사항에 알 수 없는 재료가 있어요. 재료 이름을 바꾸거나 재고 품목으로 먼저 등록해 주세요.',
  SELECTED_ITEM_UNAVAILABLE: '선택한 재료를 사용할 수 없어요. 현재 사용 중인 재료를 다시 선택해 주세요.',
  SELECTED_ITEMS_MISMATCH: '고른 재료를 모두 넣으면 실제로 파는 메뉴처럼 어울리게 만들기 어려워요 (예: 음료에 식빵). 어울리지 않는 재료를 빼거나 메뉴 종류를 바꿔서 다시 추천받아 주세요.',
  TIMED_OUT: 'AI 응답이 늦어 추천을 멈췄어요. 잠시 후 다시 추천받아 주세요.',
  AI_SERVICE_NOT_CONFIGURED: 'AI 서비스가 아직 설정되지 않아 신메뉴를 추천할 수 없어요.',
  AI_SERVICE_UNAVAILABLE: 'AI 서비스에 연결할 수 없어요. 잠시 후 다시 추천받아 주세요.',
}
export const newMenuFailureMessage = (code) => NEW_MENU_FAILURE_MESSAGE[code] ?? '신메뉴를 추천하지 못했어요. 잠시 후 다시 추천받아 주세요.'

/**
 * 목표 원가율 입력 검사. 숫자를 곱하면 부동소수 오차로 20.1 같은 값이 막히므로 입력 글자로 자릿수를 본다.
 * 서버 MenuSettingRequest 와 같은 기준: 0 초과 100 이하, 정수 세 자리 · 소수 둘째 자리까지
 */
export function targetCostRateError(text) {
  const value = String(text ?? '').trim()
  const rate = Number(value)
  if (!/^\d{1,3}(\.\d{1,2})?$/.test(value) || !(rate > 0) || rate > 100) return '목표 원가율은 0보다 크고 100 이하인 숫자로, 소수 둘째 자리까지 입력해 주세요.'
  return ''
}

/** 레시피 초안 검증 이유 코드(RecipeDraftValidateResponse.Reason) → 줄 안내 */
export const DRAFT_LINE_NOTE = {
  NEW_ITEM: '매장에 없는 새 재료예요. 재고 품목을 등록하거나 기존 품목을 골라 주세요.',
  ITEM_NOT_FOUND: '매장 품목에서 찾지 못했어요. 재고 품목을 골라 주세요.',
  ITEM_AMBIGUOUS: '이름이 같은 품목이 여러 개예요. 맞는 품목을 골라 주세요.',
  ITEM_INACTIVE: '사용 중지된 품목이에요. 다른 품목을 고르거나 재고에서 다시 사용해 주세요.',
  DUPLICATE_ITEM: '같은 재료가 두 번 들어 있어요. 한 줄로 합쳐 주세요.',
  UNKNOWN_UNIT: '알 수 없는 단위예요. 품목을 고르고 사용량을 다시 확인해 주세요.',
  UNIT_MISMATCH: '품목의 관리 단위와 맞지 않는 단위예요. 품목과 사용량을 다시 확인해 주세요.',
  INVALID_QTY: '사용량이 올바르지 않아요. 0보다 큰 값으로 입력해 주세요.',
  OVER_DEDUCTED: '기본 레시피 사용량보다 많이 빼요. 빼는 양을 줄여 주세요.',              // 옵션 초안 (#220)
  NOT_IN_BASE_RECIPE: '기본 레시피의 모든 주문 재료가 아니라서 뺄 수 없어요.',            // 옵션 초안 (#220, Python 검사)
}

/** 옵션 초안(기본 대비 증감량)에서 기본 메뉴와 다르게 안내하는 줄 (음수가 정상이라 "0보다 큰 값"이 아니다) */
const OPTION_DRAFT_LINE_NOTE = { ...DRAFT_LINE_NOTE, INVALID_QTY: '사용량이 올바르지 않아요. 0이 아닌 값으로 입력해 주세요.' }

export const COST_STATUS_LABEL = { COMPLETE: '계산 완료', MISSING_COST: '단가 보완 필요', NO_RECIPE: '레시피 등록 필요' }

/**
 * 포장 · 배달 원가 한 줄 (#357). 원가 칸은 매장 주문 기준이고, 포장 · 배달 전용 줄(컵 · 뚜껑 등)이 있으면 포장 원가가 달라진다.
 * 매장과 같으면 '' (따로 보여 주지 않는다). 단가가 없는 품목이 있으면 그 품목을 알려 준다.
 */
export function takeoutCostText(cost) {
  const takeout = cost?.takeout
  if (!takeout) return ''
  if (takeout.status === 'MISSING_COST') {
    // 매장 기준에서 이미 알려 준 품목은 빼고, 포장 · 배달 줄에만 있는 품목만 알려 준다
    const already = cost.missingCostItemIds ?? []
    const extra = takeout.lines.filter((line) => takeout.missingCostItemIds.includes(line.itemId) && !already.includes(line.itemId))
    return extra.length ? '포장 · 배달 원가: 단가가 없는 품목 ' + extra.map((line) => line.itemName).join(', ') : ''
  }
  if (takeout.status !== 'COMPLETE') return ''
  // 매장 원가를 못 구해도(단가 없음 · 레시피 없음) 포장 원가는 보여 준다. 둘 다 계산됐고 같을 때만 숨긴다
  if (cost.status === 'COMPLETE' && Number(takeout.cost) === Number(cost.cost)) return ''
  const amount = (value) => won(Math.round(Number(value))) + '원'
  const rate = takeout.costRate == null ? '' : ' · 원가율 ' + Number(takeout.costRate).toFixed(1) + '%'
  return '포장 · 배달 원가 ' + amount(takeout.cost) + rate + ' · 1개당 이익 ' + amount(takeout.grossProfit)
}

/**
 * 매장 원가를 못 구했을 때의 제목 · 안내 (MenuCostSummary). 포장 · 배달 전용 줄만 있는 옵션(예: 슬리브 추가)은
 * 매장 기준이 NO_RECIPE 여도 레시피 등록을 안내하지 않는다 — 포장 · 배달 원가는 takeoutCostText 가 아래에 보여 준다.
 */
export function costNotice(cost) {
  if (cost.status === 'NO_RECIPE' && cost.takeout && cost.takeout.status !== 'NO_RECIPE') {
    return { title: '포장 · 배달 전용 레시피', text: '매장 주문에는 쓰는 재료가 없어요.' }
  }
  const missing = cost.lines.filter((line) => cost.missingCostItemIds.includes(line.itemId)).map((line) => line.itemName)
  return {
    title: '원가 ' + COST_STATUS_LABEL[cost.status],
    text: cost.status === 'NO_RECIPE' ? '레시피를 등록하면 원가를 계산해요.' : '단가가 없는 품목: ' + missing.join(', ') + ' · 재고 품목에서 단가를 입력해 주세요.',
  }
}
export const NEW_DAYS = 7

export const unitLabel = (unit) => UNIT_LABEL[unit] ?? unit ?? ''
export const sizeLabel = (size) => SIZES.find((entry) => entry.value === size)?.label ?? size
export const monthText = (month) => month + '월'
export const seasonText = (menu) => menu.seasonStartMonth ? monthText(menu.seasonStartMonth) + '~' + monthText(menu.seasonEndMonth) : '상시'
export const koreaMonth = (now = new Date()) => Number(new Intl.DateTimeFormat('en-US', { timeZone: 'Asia/Seoul', month: 'numeric' }).format(now))
export const koreaToday = (now = new Date()) => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).format(now)
export const addDays = (date, days) => new Date(new Date(date + 'T12:00:00Z').getTime() + days * 86400000).toISOString().slice(0, 10)
export const daysBetween = (from, to) => Math.round((new Date(to + 'T12:00:00Z') - new Date(from + 'T12:00:00Z')) / 86400000) + 1

export function inSeason(menu, month) {
  if (!menu.seasonStartMonth) return true
  const from = menu.seasonStartMonth, to = menu.seasonEndMonth
  return from <= to ? month >= from && month <= to : month >= from || month <= to
}

/** 목록 · 기록에서 쓰는 메뉴 상태 (삭제 → 판매 중지 → 품절 → 시즌 외 → 판매 중 순으로 본다) */
export function menuState(menu, month = koreaMonth()) {
  if (menu.deletedAt) return { code: 'DELETED', label: '삭제됨', tone: 'gray' }
  if (menu.saleStatus === 'INACTIVE') return { code: 'PAUSED', label: '판매 중지', tone: 'gray' }
  if (menu.saleStatus === 'SOLD_OUT') return { code: 'SOLD_OUT', label: '품절', tone: 'amber' }
  if (!inSeason(menu, month)) return { code: 'OFF_SEASON', label: '시즌 외', tone: 'amber' }
  return { code: 'SELLING', label: '판매 중', tone: 'ok' }
}

/** 앱에서 등록한 지 7일이 안 된 메뉴 (POS에서 불러온 메뉴는 표시하지 않는다) */
export const isNewMenu = (menu, now = new Date()) => menu.source !== 'POS' && Boolean(menu.createdAt) && now - new Date(menu.createdAt) < NEW_DAYS * 86400000

export const categoryOf = (categories, name) => name ? categories.find((entry) => entry.name.toLowerCase() === name.toLowerCase()) ?? null : null
export const groupOf = (categories, menu) => categoryOf(categories, menu.category)?.group ?? null

/** 온도 표시를 뺀 메뉴 이름 — '아메리카노 (HOT)' · '아이스 아메리카노' → '아메리카노' */
export const baseMenuName = (name) => name.replace(/\s*\((HOT|ICE)\)\s*$/i, '').replace(/^(아이스|따뜻한)\s+/, '').trim()

/**
 * 목록 화면용 묶음 — 같은 카테고리에서 이름이 같고 온도만 다른 메뉴(HOT 하나 · ICE 하나)를 한 줄로 묶는다.
 * 데이터는 메뉴마다 따로 두고 화면에서만 묶는다. 한 메뉴가 HOT · ICE 를 모두 가졌거나 같은 온도가 겹치면 묶지 않는다.
 * @returns [{ key, name, members }] — 원래 순서(묶음은 첫 메뉴 자리), members 는 HOT → ICE 순
 */
export function groupByTemperature(menus) {
  const single = (menu) => (menu.temperatures ?? []).length === 1
  const buckets = new Map()
  for (const menu of menus) {
    const key = single(menu) ? (menu.category ?? '') + '|' + baseMenuName(menu.name) : 'one|' + menu.id
    if (!buckets.has(key)) buckets.set(key, [])
    buckets.get(key).push(menu)
  }
  const out = []
  for (const [key, members] of buckets) {
    const temps = members.map((menu) => menu.temperatures[0])
    if (members.length < 2 || new Set(temps).size !== members.length) {
      members.forEach((menu) => out.push({ key: 'one|' + menu.id, name: menu.name, members: [menu] }))
      continue
    }
    out.push({ key, name: baseMenuName(members[0].name), members: [...members].sort((a, b) => TEMPERATURES.indexOf(a.temperatures[0]) - TEMPERATURES.indexOf(b.temperatures[0])) })
  }
  const first = (group) => Math.min(...group.members.map((menu) => menus.indexOf(menu)))
  return out.sort((a, b) => first(a) - first(b))
}

// ---- 메뉴 입력 ----

export const emptyMenuDraft = (category = '') => ({ id: null, name: '', category, price: '', spec: null, seasonStartMonth: 12, seasonEndMonth: 2, sizes: [], temperatures: [], expectedDailySales: '' })

export const draftFromMenu = (menu) => ({
  id: menu.id, name: menu.name, category: menu.category ?? '', price: Number(menu.price), spec: menu.spec ?? null,
  seasonStartMonth: menu.seasonStartMonth ?? 12, seasonEndMonth: menu.seasonEndMonth ?? 2,
  sizes: [...(menu.sizes ?? [])], temperatures: [...(menu.temperatures ?? [])],
  expectedDailySales: menu.expectedDailySales == null ? '' : String(menu.expectedDailySales),
})

export function validateMenuDraft(draft, categories) {
  if (!draft.name?.trim()) return '메뉴명을 입력해 주세요. 공백만 입력할 수는 없어요.'
  if (draft.name.trim().length > 100) return '메뉴명은 100자 이내로 입력해 주세요.'
  const price = Number(draft.price)
  if (draft.price === '' || !Number.isSafeInteger(price) || price <= 0 || price > 100000000) return '판매가는 0보다 큰 정수로 입력해 주세요.'
  if (!draft.category?.trim()) return '메뉴 카테고리를 선택해 주세요.'
  if (categoryOf(categories, draft.category)?.seasonal) {
    const months = [draft.seasonStartMonth, draft.seasonEndMonth]
    if (!months.every((month) => Number.isInteger(Number(month)) && month >= 1 && month <= 12)) return '시즌의 시작 월과 종료 월을 선택해 주세요.'
  }
  if (draft.sizes.some((size) => !SIZES.some((entry) => entry.value === size)) || draft.temperatures.some((value) => !TEMPERATURES.includes(value))) return '사이즈와 HOT/ICE 선택을 확인해 주세요.'
  const sales = String(draft.expectedDailySales ?? '').trim()
  if (sales !== '' && !(/^\d+$/.test(sales) && Number(sales) >= 1 && Number(sales) <= 100000)) return '하루 예상 판매량은 1 ~ 100,000 사이 정수로 입력해 주세요.'
  return ''
}

/** 서버 MenuRequest. 시즌 기간은 시즌 카테고리일 때만 보낸다 */
export function toMenuRequest(draft, categories) {
  const seasonal = Boolean(categoryOf(categories, draft.category)?.seasonal)
  return {
    name: draft.name.trim(), category: draft.category.trim(), price: Number(draft.price), spec: draft.spec ?? null,
    seasonStartMonth: seasonal ? Number(draft.seasonStartMonth) : null, seasonEndMonth: seasonal ? Number(draft.seasonEndMonth) : null,
    sizes: SIZES.map((entry) => entry.value).filter((size) => draft.sizes.includes(size)),
    temperatures: TEMPERATURES.filter((value) => draft.temperatures.includes(value)),
    // 수정은 통째로 바꾸므로 비우면 null 을 보내 지운다 (예측 없는 신메뉴의 재고 부족 기준에 쓴다, #327 후속)
    expectedDailySales: String(draft.expectedDailySales ?? '').trim() === '' ? null : Number(draft.expectedDailySales),
  }
}

// ---- 레시피 ----

/** 화면 레시피 줄: { itemId, name, unit, quantity, appliesTo }. itemId 가 없으면 재고 품목을 골라야 저장할 수 있다 */
export const recipeRowsFromResponse = (recipe) => (recipe?.items ?? []).map((line) => ({
  itemId: line.itemId, name: line.itemName, unit: line.unit, quantity: Number(line.quantity), appliesTo: line.appliesTo ?? 'ALL',
}))

/**
 * AI 레시피 초안(제안) → 화면 레시피 줄. payload.lines 와 evidence.lines(서버 검증 결과)는 같은 순서 · 개수다.
 * 사용량 · 단위는 서버가 관리 단위로 바꾼 값(normalizedQty · unit)이 있으면 그 값을 쓴다 (새 재료 NEW_ITEM 도 G · ML · EA 로 바꿔 온다).
 * 그래야 새 재료를 품목으로 등록해 고른 뒤에도 0.2 L 가 0.2 ML 로 저장되지 않는다. 매장 품목을 찾지 못한 줄은 품목을 비워 둔다.
 */
export function recipeRowsFromSuggestion(suggestion, { delta = false } = {}) {
  const notes = delta ? OPTION_DRAFT_LINE_NOTE : DRAFT_LINE_NOTE
  const lines = suggestion?.payload?.lines ?? []
  const checks = suggestion?.evidence?.lines ?? []
  return lines.map((line, index) => {
    const check = checks[index] ?? {}
    const found = check.ok && check.itemId != null
    return {
      itemId: found ? check.itemId : null,
      name: line.itemName,
      unit: check.unit ?? line.unit,
      quantity: Number(check.normalizedQty ?? line.quantity),
      appliesTo: 'ALL',
      note: found ? '' : notes[check.reason] ?? '재고 품목을 골라 주세요.',
    }
  })
}

/** delta: 옵션 레시피(기본 대비 증감량, 음수 가능 · 0 불가). 기본 메뉴는 양수, '모든 주문' 줄이 한 줄 이상 */
export function validateRecipeRows(rows, { delta = false } = {}) {
  const seen = new Set()
  for (const row of rows) {
    if (row.itemId == null) return (row.name ? `'${row.name}'의 ` : '') + '재고 품목을 골라 주세요. 레시피에는 등록된 품목만 쓸 수 있어요.'
    if (seen.has(row.itemId)) return '같은 재료를 두 번 넣었어요. 한 줄로 합쳐 주세요.'   // 주문 유형이 달라도 품목은 한 줄 (서버 규칙)
    seen.add(row.itemId)
    const quantity = Number(row.quantity)
    const invalid = row.quantity === '' || !Number.isFinite(quantity) || (delta ? quantity === 0 : quantity <= 0) || Math.abs(quantity) > 1000000 || Math.abs(quantity * 1000 - Math.round(quantity * 1000)) > 0.00001
    if (invalid) return delta ? '재료 증감량은 0이 아닌 숫자로, 소수점 셋째 자리까지 입력해 주세요.' : '재료 사용량은 0보다 큰 숫자로, 소수점 셋째 자리까지 입력해 주세요.'
  }
  if (!delta && rows.length && !rows.some((row) => (row.appliesTo ?? 'ALL') === 'ALL')) return "'모든 주문'에 쓰는 재료가 한 줄 이상 있어야 해요."
  return ''
}

export const toRecipeItems = (rows) => rows.map((row) => ({ itemId: row.itemId, quantity: Number(row.quantity), appliesTo: row.appliesTo ?? 'ALL' }))

/** 저장할 필요가 있는지 (품목 · 사용량 · 주문 유형이 모두 같으면 같은 레시피) */
export function sameRecipe(a, b) {
  const key = (rows) => rows.map((row) => row.itemId + ':' + (row.appliesTo ?? 'ALL') + ':' + Number(row.quantity)).sort().join('|')
  return key(a) === key(b)
}

/**
 * 옵션 적용 미리보기: 기본 레시피('모든 주문' 줄) + 고른 옵션 레시피를 품목별로 더한다. 가격도 더한다.
 * 음수가 되는 품목이 있으면 error 를 준다 (판매 차감이 NEEDS_FIX 가 되는 경우).
 */
export function previewOptions(menu, baseRows, selected) {
  const result = new Map()
  for (const row of [...baseRows, ...selected.flatMap((option) => option.rows)].filter((entry) => (entry.appliesTo ?? 'ALL') === 'ALL')) {
    const previous = result.get(row.itemId)
    result.set(row.itemId, { ...row, quantity: Math.round(((previous?.quantity ?? 0) + Number(row.quantity)) * 1000) / 1000 })
  }
  const rows = [...result.values()]
  return {
    price: Number(menu.price) + selected.reduce((sum, option) => sum + Number(option.price), 0),
    rows: rows.filter((row) => row.quantity !== 0),
    error: rows.some((row) => row.quantity < 0) ? '기본 레시피보다 차감량이 큰 재료가 있어요. 레시피를 확인해 주세요.' : '',
  }
}

// ---- 분석 ----

/** 분석 기간 기본값: 어제까지 n일 (오늘 판매는 아직 다 들어오지 않았다) */
export function recentRange(days, now = new Date()) {
  const to = addDays(koreaToday(now), -1)
  return { from: addDays(to, 1 - days), to }
}

export const changeText = (rate) => rate == null ? '비교 자료 없음' : (rate >= 0 ? '+' : '') + Number(rate).toFixed(1) + '%'

// ---- AI 신메뉴 추천 (UF-16 2~5단계) ----

/** 맥락의 부족한 자료 코드 → 화면 안내 (contracts/new-menu/README.md) */
export const DATA_GAP_LABEL = {
  SALES_NOT_RECEIVED: '최근 28일 판매 자료를 받지 못해 판매 근거 없이 추천했어요.',
  SALES_PARTIAL: '판매 자료를 다 받지 못한 날이 있어 판매 변화 근거가 불완전해요.',
  MISSING_UNIT_COST: '단가가 없는 재고 품목이 있어 원가를 계산하지 못할 수 있어요.',
  // #234 전 추천은 재고를 알아도 이 코드가 저장됐다. 저장된 기록에도 그대로 붙으므로 "재고를 몰랐다" 고 단정하지 않는다
  STOCK_NOT_PROVIDED: '재고 수량이 추천 근거에 반영되지 않았을 수 있어요.',
}

/** 추천 상세의 원가 상태 (서버 costStatus) */
export const SUGGESTION_COST_STATUS = {
  COMPLETE: '원가 계산 완료',
  NEW_ITEMS: '새 재료가 있어 원가를 계산하지 못했어요. 재고에 품목과 단가를 등록하면 계산돼요.',
  MISSING_COST: '단가가 없는 재료가 있어 원가를 계산하지 못했어요. 재고 품목에 단가를 입력해 주세요.',
  INVALID: '재료 연결이나 단위가 맞지 않는 줄이 있어요. 재료를 다시 골라 주세요.',
}

/** 품목을 고른 뒤 남길 안내: AI 초안 단위가 고른 품목의 관리 단위와 다르면 사용량을 다시 보라고 알린다 */
export function draftUnitNote(row, item) {
  if (row.draftUnit == null || row.draftUnit === item.unit) return ''
  return `AI 초안은 ${Number(row.draftQuantity)}${unitLabel(row.draftUnit)}였어요. ${unitLabel(item.unit)} 기준 사용량으로 다시 입력해 주세요.`
}

// 재료 줄 단위 → 재고 품목 관리 단위. 서버가 관리 단위로 못 바꾼 줄은 AI 초안 단위('ml' · 'kg' 등)가 그대로 온다
const ITEM_UNIT_OF = { g: 'G', kg: 'G', ml: 'ML', l: 'ML', ea: 'EA', 개: 'EA' }

/** 재료 줄 단위로 새 품목의 관리 단위를 정한다. 모르는 단위면 '' (사장님이 고른다 — 관리 단위는 저장 뒤 못 바꾼다) */
export const itemUnitFromRow = (unit) => ITEM_UNIT_OF[String(unit ?? '').trim().toLowerCase()] ?? ''

/** 팝업에서 등록한 품목을 줄에 연결할 때 남길 안내: AI 초안 단위 안내가 없고 줄 단위가 품목 관리 단위와 다르면 사용량을 다시 보라고 알린다 */
export function linkedUnitNote(row, item) {
  const draft = draftUnitNote(row, item)
  if (draft || !row.unit || row.unit === item.unit) return draft
  return `레시피 단위(${unitLabel(row.unit)})와 품목 관리 단위(${unitLabel(item.unit)})가 달라요. ${unitLabel(item.unit)} 기준 사용량으로 다시 입력해 주세요.`
}

/** 추천 상세의 레시피 줄 → 레시피 편집기 줄. 매장 품목을 찾은 줄만 품목이 채워지고, 새 재료 · 못 찾은 줄은 사장님이 고른다 */
export const rowsFromSuggestion = (detail) => (detail?.lines ?? []).map((line) => {
  const found = line.ok && line.itemId != null
  return {
    itemId: found ? line.itemId : null, name: line.itemName, unit: line.unit, quantity: Number(line.quantity), appliesTo: 'ALL',
    note: found ? '' : DRAFT_LINE_NOTE[line.reason] ?? '재고 품목을 골라 주세요.',
    // 품목을 고르면 단위가 그 품목의 관리 단위로 바뀌므로 AI 초안의 수량 · 단위를 안내로 남긴다
    ...(found ? {} : { draftQuantity: Number(line.quantity), draftUnit: line.unit }),
  }
})

/** 추천 → 메뉴 추가 폼 시작 값. 판매가는 서버가 계산한 추천 판매가 (없으면 비워 사장님이 정한다) */
export function suggestionDraft(detail, categories) {
  const category = categoryOf(categories, detail?.category)?.name ?? detail?.category ?? ''
  return { ...emptyMenuDraft(category), name: detail?.menuName ?? '', price: detail?.suggestedPrice == null ? '' : Number(detail.suggestedPrice) }
}

/**
 * 트렌드 근거 요약: 검색어마다 첫 주 · 마지막 주 · 최고 상대 관심도와 자료가 있는 주 수 (#272).
 * 네이버 응답은 검색이 적은 주를 빼고 준다. 그래서 첫 자료 · 마지막 자료를 첫 주 · 최근 주로 보지 않고,
 * 그 주(startDate · endDate 가 든 주)의 자료가 없으면 null('자료 적음')로 둔다. 주는 startDate 부터 7일씩이다
 */
export function trendSummary(trends) {
  if (!trends) return null
  if (!trends.available) return { available: false, reason: trends.reason, rows: [] }
  const totalWeeks = trends.startDate && trends.endDate ? Math.floor((daysBetween(trends.startDate, trends.endDate) - 1) / 7) + 1 : null
  const lastWeek = totalWeeks ? addDays(trends.startDate, 7 * (totalWeeks - 1)) : null
  return {
    available: true, mock: Boolean(trends.mock), startDate: trends.startDate, endDate: trends.endDate, fetchedAt: trends.fetchedAt ?? null,
    totalWeeks,
    rows: (trends.results ?? []).map((result) => {
      const data = result.data ?? []
      const ratioOf = (period) => {
        const point = period ? data.find((entry) => entry.period === period) : null
        return point ? Number(point.ratio) : null
      }
      const ratios = data.map((point) => Number(point.ratio))
      return {
        keyword: result.keyword, first: ratioOf(trends.startDate), latest: ratioOf(lastWeek),
        peak: ratios.length ? Math.max(...ratios) : null, weeks: data.length,
      }
    }),
  }
}

/** 네이버 데이터랩 검색어 트렌드 (검색어를 주소에 넣어 바로 여는 방식은 공식으로 없어서 첫 화면으로 건다) */
export const NAVER_DATALAB_TREND_URL = 'https://datalab.naver.com/keyword/trendSearch.naver'

/**
 * 트렌드 근거의 출처 링크 (구현-4-5 참고 링크, #203). 실제로 조회한 네이버 데이터랩 값일 때만 준다.
 * 조회하지 않았거나 · 못 했거나 · 예시(목업) 데이터면 null (가짜 값에 진짜 출처를 달지 않는다)
 */
export function trendSourceLink(trends) {
  if (!trends?.available || trends.mock || trends.source !== 'NAVER_DATALAB') return null
  return { url: NAVER_DATALAB_TREND_URL, label: '네이버 데이터랩에서 보기' }
}

// ---- 요즘 카페 트렌드 키워드 버튼 (#442, 조회 API #441) ----

export const TREND_KEYWORD_MAX = 4

/**
 * 조회 응답 → 버튼용 자료 { keyword, reason }. 키워드는 앞뒤 공백을 빼고 빈 것 · 같은 것을 뺀 뒤 최대 4개.
 * 근거 글(sources)은 화면에 보이지 않아 옮기지 않는다. 보여 줄 키워드가 없으면 null (화면이 버튼을 숨긴다).
 * baseText: '2026-12-04' → '12월 4일 기준' (날짜 글자를 그대로 읽는다. 시간대 계산 없음)
 */
export function trendKeywordsView(data) {
  const seen = new Set()
  const keywords = []
  for (const entry of data?.keywords ?? []) {
    const keyword = typeof entry?.keyword === 'string' ? entry.keyword.trim() : ''
    if (!keyword || seen.has(keyword)) continue
    seen.add(keyword)
    keywords.push({ keyword, reason: entry.reason ?? '' })
  }
  if (keywords.length === 0) return null
  const [, month, day] = /^\d{4}-(\d{2})-(\d{2})$/.exec(data.baseDate ?? '') ?? []
  return { baseText: month ? `${Number(month)}월 ${Number(day)}일 기준` : '', keywords: keywords.slice(0, TREND_KEYWORD_MAX) }
}

/**
 * 화면에 보일 키워드 목록 (useTrendKeywords 결과 → trendKeywordsView 결과 또는 null).
 * 다시 조회하다 실패하면 TanStack Query 가 전에 받은 data 를 남겨 두므로, 실패면 그 목록도 쓰지 않는다.
 */
export function shownTrendKeywords(query) {
  return query.isError ? null : query.data ?? null
}

/**
 * 추천에 보낼 키워드. 고른 키워드가 지금 목록(trendKeywordsView)에 있을 때만 그 키워드, 아니면 null(선택 안 함).
 * 목록이 바뀌거나 조회에 실패하면 예전에 고른 키워드를 보내지 않는다.
 */
export function pickedTrendKeyword(view, keyword) {
  return view?.keywords.some((entry) => entry.keyword === keyword) ? keyword : null
}

const seoulClock = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })

/** 트렌드 조회 시각 → '11월 30일 10:00 조회' (한국 시간) */
export function fetchedAtText(timestamp) {
  if (!timestamp) return ''
  const date = new Date(timestamp)
  const [, month, day] = koreaToday(date).split('-').map(Number)
  return `${month}월 ${day}일 ${seoulClock.format(date)} 조회`
}

/** 추천 판매가로 판 원가율 안내. 100원 단위 반올림으로 목표와 다를 때만 그 이유를 붙인다 */
export function suggestedCostRateNote(detail) {
  if (detail?.suggestedCostRate == null) return ''
  const rate = Number(detail.suggestedCostRate)
  return Number(detail.targetCostRate) === rate ? '' : '100원 단위로 반올림해서 목표와 조금 달라요'
}

/** 계절 판단에 쓴 날짜(YYYY-MM-DD) → 계절 이름 */
export function seasonOf(date) {
  if (!date) return null
  const month = Number(date.slice(5, 7))
  return month >= 3 && month <= 5 ? '봄' : month >= 6 && month <= 8 ? '여름' : month >= 9 && month <= 11 ? '가을' : '겨울'
}

// ---- AI 메뉴 개선 추천 (#138 · #185) ----

/** 목표 원가율 그룹 (서버 MenuCostGroup). key 는 설정 응답 · 저장 요청의 칸 이름 */
export const COST_GROUPS = [
  { group: 'DRINK', key: 'drinkCostRate', label: '우유 없는 음료' },
  { group: 'MILK_DRINK', key: 'milkDrinkCostRate', label: '우유 든 음료' },
  { group: 'DESSERT', key: 'dessertCostRate', label: '디저트' },
]
/** 카테고리를 등록하지 않은 메뉴는 그룹이 없다 (매장 기본 목표 원가율) */
export const costGroupLabel = (group) => COST_GROUPS.find((entry) => entry.group === group)?.label ?? '그룹 없음'

/** 개선 후보 이유 (MenuImproveTarget.Reason) */
export const IMPROVE_REASON_LABEL = {
  COST_RATE_OVER_TARGET: '원가율이 목표보다 높아요',
  PROFIT_DROPPED: '1개당 이익이 줄었어요',
}
/** 원가를 계산할 수 없어 판단하지 못한 이유 (MenuImproveTarget.Excluded) */
export const IMPROVE_EXCLUDED_LABEL = {
  NO_RECIPE: '레시피가 없어요',
  MISSING_COST: '단가가 없는 재료가 있어요',
  NO_PRICE: '판매가가 0원이에요',
}

/** 원가율 % 표시. 모르면 '—' (0% 가 아니다) */
export const rateText = (rate) => rate == null ? '—' : Number(rate).toFixed(1) + '%'

/** 설정 응답 → 그룹 원가율 입력값 (정하지 않은 그룹은 빈칸 = 기본 원가율) */
export const groupCostRatesForm = (setting) => Object.fromEntries(COST_GROUPS.map(({ key }) => [key, setting?.[key] == null ? '' : String(Number(setting[key]))]))

/** 그룹 원가율 입력 검사: 빈칸은 기본 원가율을 쓰고, 값이 있으면 목표 원가율과 같은 기준 */
export function groupCostRatesError(form) {
  for (const { key, label } of COST_GROUPS) {
    const value = String(form?.[key] ?? '').trim()
    if (value && targetCostRateError(value)) return label + ': ' + targetCostRateError(value)
  }
  return ''
}

/** 그룹 원가율 입력 → 저장 요청 (빈칸은 null = 비움) */
export const toGroupCostRates = (form) => Object.fromEntries(COST_GROUPS.map(({ key }) => {
  const value = String(form?.[key] ?? '').trim()
  return [key, value ? Number(value) : null]
}))

/** 목표 원가율 % 표시: 저장된 값 그대로 (20.12% 를 20.1% 로 반올림해 설정 화면과 달라 보이지 않게) */
export const targetRateText = (rate) => rate == null ? '—' : Number(rate) + '%'

/** 카테고리 · 그룹 표시. 이름이 같으면 한 번만 (디저트 · 디저트 → 디저트) */
export function categoryGroupText(category, group) {
  const groupLabel = costGroupLabel(group)
  if (!category) return '카테고리 없음 · ' + groupLabel
  return category === groupLabel ? category : category + ' · ' + groupLabel
}

/** 1개당 이익 변화 한 줄. 비교할 수 없으면 그렇게, 같으면 '같아요' (+0.0% 대신) */
export function profitChangeLine(target, money = (value) => String(value)) {
  if (target.previousGrossProfit == null) return '28일 전과 비교할 수 없어요'
  if (target.profitChangeRate != null && Number(target.profitChangeRate) === 0) return `${money(target.grossProfit)} · 28일 전과 같아요`
  return `${money(target.previousGrossProfit)} → ${money(target.grossProfit)} (${changeText(target.profitChangeRate)})`
}

/** 추천 당시 단가가 오른 재료만 (evidence.lines). 내린 재료 · 그대로인 재료 · 단가를 모르는 재료는 빼서 '원가가 오른 재료'에 섞이지 않게 */
export const raisedLines = (lines) => (lines ?? []).filter((line) =>
  line.previousUnitCost != null && line.unitCost != null && Number(line.unitCost) > Number(line.previousUnitCost))

/**
 * 개선 후보가 없을 때 안내. 원가를 계산할 수 없어 판단하지 못한 메뉴가 있으면 '모두 목표 안'이라고 하지 않는다
 * (서버는 문제없는 메뉴를 돌려주지 않아서, 판단한 메뉴가 하나도 없을 수도 있다)
 */
export function improveEmptyMessage(excludedCount) {
  if (excludedCount > 0) {
    return {
      title: '판단할 수 있는 메뉴 중에는 개선이 필요한 메뉴가 없어요',
      body: `원가를 계산할 수 없는 메뉴 ${excludedCount}개는 판단하지 못했어요. 아래에서 레시피와 재료 단가를 확인해 주세요.`,
    }
  }
  return { title: '개선이 필요한 메뉴가 없어요', body: '판매 중인 메뉴의 원가율과 이익이 목표 안에 있어요.' }
}


/** 긴 사실 설명 뒤에 있는 실제 개선 방향을 우선한다. 없는 문장이나 수치는 만들지 않는다. */
export function improveDirectionSummary(text = '') {
  const sentences = text.split(/(?<=[.!?。])\s+|\n+/u).map((line) => line.trim()).filter(Boolean)
  const advice = sentences.filter((line) => /제안(?:으로|해|하|드)|권장|추천(?:해|하|드)|(?:확인|검토|점검|조정)(?:해|하|을)|개선 방향|대안|낮추|낮출|줄이|줄여|바꾸|바꿔|조절|변경/.test(line))
  const summary = (advice.length ? advice : sentences).slice(0, 2).join(' ')
  return [...summary].length > 220 ? `${[...summary].slice(0, 220).join('')}…` : summary
}
