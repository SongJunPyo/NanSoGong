// 서버 재고 응답 → 화면 글자 (#178). 서버 코드 · 수량을 그대로 받고, 한글 표시 · 단위 환산만 여기서 한다.
// 수량은 관리 단위(unit: G · ML · EA). 구매 단위(purchaseUnit, packSize)는 보여 주기 · 입력 환산에만 쓴다.

/**
 * 상태 표시와 정렬 순서 (#178 정할 것 3). order 가 작을수록 위
 *   뱃지는 글자 + 기호(mark)로 색 없이도 구분한다. badge: 뱃지 색 · bar: 막대 색
 */
export const STOCK_STATUS = {
  SHORTAGE: { label: '부족', hint: '발주 검토 기준 이하예요', mark: '●', badge: 'bg-danger-bg text-danger', bar: 'bg-danger', order: 0 },
  CHECK_NEEDED: { label: '확인 필요', hint: '기록상 수량이 0보다 적어요. 실사로 맞춰 주세요', mark: '◐', badge: 'bg-warning-bg text-amber-800', bar: 'bg-[#9CA3AF]', order: 1 },
  NOT_INITIALIZED: { label: '초기 재고 필요', hint: '초기 재고를 입력하면 남은 양을 계산해요', mark: '?', badge: 'bg-warning-bg text-amber-800', bar: 'bg-[#9CA3AF]', order: 2 },
  NO_THRESHOLD: { label: '기준 산정 전', hint: '발주 검토 기준이 아직 없어 부족 여부를 판단하지 않아요', mark: '–', badge: 'bg-surface-muted text-[#4B5563]', bar: 'bg-[#9CA3AF]', order: 3 },
  ENOUGH: { label: '여유', hint: '', mark: '○', badge: 'bg-success-bg text-success', bar: 'bg-success', order: 4 },
}

/**
 * '기준 산정 전'의 사유별 안내 (#118: 재고 현황 policy.reason). 무엇을 채우면 기준이 생기는지 알려 주고, 채울 곳이 있으면 그리로 보낸다.
 * 기준은 품목 · 공급처 · 메뉴 레시피 · 하루 예상 사용량을 저장하면 바로, 예측이 생기면 10분 안에, 그 밖에는 매일 새벽에 다시 계산한다.
 * 배송 기간을 모르면 1일로 가정해서 계산하므로 NO_SUPPLIER · NO_LEAD_TIME 은 예전 근거에만 남아 있다
 */
export const POLICY_REASONS = {
  NO_USAGE: { hint: '이 품목을 쓰는 메뉴 레시피가 없어 하루 사용량을 몰라요', action: () => ({ to: '/menu', label: '메뉴 레시피에 넣으러 가기' }) },
  NO_SUPPLIER: { hint: '공급처가 없어 언제 주문해야 할지 몰라요', action: (id) => ({ to: `/inventory/items/${id}/edit`, label: '공급처 정하러 가기' }) },
  NO_LEAD_TIME: { hint: '공급처 배송 기간을 몰라 언제 주문해야 할지 몰라요', action: (id) => ({ to: `/inventory/items/${id}/edit`, label: '배송 기간 입력하러 가기' }) },
  NO_FORECAST: { hint: '이 품목을 쓰는 메뉴의 판매 예측이 아직 없어요. 예측이 생기면 계산해요', action: null },
  FORECAST_TOO_SHORT: { hint: '판매 예측 기간이 짧아 기준을 정하지 못했어요', action: null },
  NOT_ENOUGH_HISTORY: {
    hint: '판매 기록이 7일 미만이에요. 하루 예상 사용량을 넣으면 바로 계산해요',
    action: (id) => ({ to: `/inventory/items/${id}?reorder=1`, label: '하루 예상 사용량 넣기' }),
  },
}
const NOT_CALCULATED_HINT = '발주 검토 기준을 아직 계산하지 않았어요'

/** 상태 설명 한 줄. 기준 산정 전이면 사유별로 */
export function statusHint(row) {
  if (row?.status !== 'NO_THRESHOLD') return STOCK_STATUS[row?.status]?.hint ?? ''
  return POLICY_REASONS[row.policy?.reason]?.hint ?? NOT_CALCULATED_HINT
}

/** 기준 산정 전 품목의 채우러 갈 곳 { to, label } (없으면 null) */
export function policyAction(row) {
  if (row?.status !== 'NO_THRESHOLD') return null
  return POLICY_REASONS[row.policy?.reason]?.action?.(row.itemId) ?? null
}

/** 목록 탭 (#178 정할 것 2). 서버에 없는 값(임박 · 입고 예정)으로 탭을 만들지 않는다 */
export const STOCK_TABS = [
  { key: 'all', label: '전체', statuses: [] },
  { key: 'shortage', label: '부족', statuses: ['SHORTAGE'] },
  { key: 'check', label: '확인 필요', statuses: ['CHECK_NEEDED', 'NOT_INITIALIZED', 'NO_THRESHOLD'] },
  { key: 'enough', label: '여유', statuses: ['ENOUGH'] },
]

export const UNIT_LABEL = { G: 'g', ML: 'ml', EA: '개' }
/** 품목 등록 화면의 고르는 값. 서버에 다른 값이 있으면 화면이 그 값도 보여 준다 */
export const ITEM_UNITS = Object.entries(UNIT_LABEL).map(([value, label]) => ({ value, label }))
export const ITEM_CATEGORIES = ['유제품', '원두', '시럽 · 소스', '포장재', '디저트', '기타']

/**
 * 재고 목록 분류 순서 (#567): 품목 등록 화면의 분류 순서(ITEM_CATEGORIES) → 그 밖의 분류는 가나다순 → '기타' → 분류 없음(noCategory).
 * 가나다순만 쓰면 '기타'(ㄱ)가 맨 앞에 온다. 서버 분류는 띄어쓰기가 다를 수 있어(시럽·소스) 공백을 빼고 비교한다.
 */
export function compareCategory(a, b, noCategory) {
  const rank = (name) => {
    if (name === noCategory) return 3
    const key = String(name ?? '').replace(/\s+/g, '')
    if (key === '기타') return 2
    return ITEM_CATEGORIES.some((c) => c.replace(/\s+/g, '') === key) ? 0 : 1
  }
  const index = (name) => ITEM_CATEGORIES.findIndex((c) => c.replace(/\s+/g, '') === String(name ?? '').replace(/\s+/g, ''))
  return rank(a) - rank(b) || index(a) - index(b) || String(a).localeCompare(String(b), 'ko')
}
export const PACK_LABELS = ['팩', '봉', '병', '박스', '개']
export const ITEM_TYPE_LABEL = { INGREDIENT: '원재료', PACKAGING: '포장재' }

// 완제품을 재료보다 먼저 확인한다. 딸기 케이크·치즈 케이크는 과일·치즈가 아닌 케이크다.
const ITEM_EMOJI_RULES = [
  [/베이글|bagel/, '🥯'],
  [/컵케이크|머핀|cupcake|muffin/, '🧁'],
  [/케이크|케익|티라미수|cake|tiramisu/, '🍰'],
  [/쿠키|cookie/, '🍪'],
  [/크로플|와플|croffle|waffle/, '🧇'],
  [/크루아상|크로아상|croissant/, '🥐'],
  [/도넛|도너츠|doughnut|donut/, '🍩'],
  [/타르트|tart/, '🥧'],
  [/아이스크림|icecream/, '🍨'],
  [/식빵|소금빵|토스트|브레드|bread|toast/, '🍞'],
  [/치즈|마스카포네|리코타|cheese|mascarpone|ricotta/, '🧀'],
  [/버터|butter/, '🧈'],
  [/원두|커피빈|coffeebean/, '🫘'],
  [/콜드브루|커피원액|에스프레소|coldbrew|espresso/, '☕'],
  [/초콜릿|초콜렛|초코|코코아|chocolate|cocoa/, '🍫'],
  [/딸기|스트로베리|strawberr/, '🍓'],
  [/블루베리|blueberr/, '🫐'],
  [/바나나|banana/, '🍌'],
  [/망고|mango/, '🥭'],
  [/레몬|lemon/, '🍋'],
  [/오렌지|귤|한라봉|orange|tangerine/, '🍊'],
  [/복숭아|peach/, '🍑'],
  [/파인애플|pineapple/, '🍍'],
  [/사과|apple/, '🍎'],
  [/포도|grape/, '🍇'],
  [/키위|kiwi/, '🥝'],
  [/체리|cherry/, '🍒'],
  [/코코넛|coconut/, '🥥'],
  [/아보카도|avocado/, '🥑'],
  [/우유|두유|귀리음료|milk/, '🥛'],
  [/요거트|요구르트|yogurt|yoghurt/, '🥣'],
  [/계란|달걀|\beggs?\b/, '🥚'],
  [/벌꿀|꿀|honey/, '🍯'],
]

/** 이름으로 알아볼 수 있는 품목만 장식한다. 분류로 추측하지 않고 미확인은 중립 아이콘을 쓴다. */
export function inventoryItemEmoji(name) {
  const normalized = String(name ?? '').normalize('NFKC').toLowerCase().replace(/[\s_-]+/g, '')
  return ITEM_EMOJI_RULES.find(([pattern]) => pattern.test(normalized))?.[1] ?? null
}

export const COUNT_TYPE_LABEL = { INITIAL: '초기 재고', COUNT: '실사' }
export const TXN_TYPE_LABEL = { SALE: '판매', CANCEL: '판매 취소', RECEIPT: '입고', DISPOSAL: '폐기', LOSS: '손실' }
export const ADJUSTMENT_TYPES = [
  { value: 'DISPOSAL', label: '폐기', hint: '상하거나 기한이 지나 버렸어요' },
  { value: 'LOSS', label: '손실', hint: '쏟음 · 파손 · 분실' },
]

/** 상태 순 → 서버가 준 이름 순 유지 (안정 정렬) */
export function sortByStatus(rows) {
  const order = (row) => STOCK_STATUS[row.status]?.order ?? 99
  return [...(rows ?? [])].sort((a, b) => order(a) - order(b))
}

/** 숫자 글자: 천 단위 쉼표, 소수는 maxDigits 자리까지 (끝의 0은 지움) */
export function formatNumber(value, maxDigits = 3) {
  const number = Number(value)
  if (value === null || value === undefined || value === '' || !Number.isFinite(number)) return ''
  return number.toLocaleString('ko-KR', { maximumFractionDigits: maxDigits })
}

/** 관리 단위 수량: 4000, 'ML' → '4,000ml' */
export function formatQty(qty, unit, maxDigits = 3) {
  const text = formatNumber(qty, maxDigits)
  return text === '' ? '' : `${text}${UNIT_LABEL[unit] ?? ''}`
}

/**
 * 포장 규격이 있으면 구매 단위로 환산할 수 있다.
 * 1개 = 1개처럼 포장 크기가 1이면 낱개 품목으로 본다 (품목 등록 화면이 낱개 품목을 packSize 1 로 저장한다)
 */
export function hasPack(item) {
  const size = Number(item?.packSize)
  return Boolean(item?.purchaseUnit) && size > 0 && size !== 1
}

/** 관리 단위 → 구매 단위 수 (소수 첫째 자리까지): 4300, packSize 1000 → 4.3 */
export function toPackCount(qty, packSize) {
  return Math.round((Number(qty) / Number(packSize)) * 10) / 10
}

/**
 * 재고 줄의 수량 글자. 서버 추정값이라는 걸 항상 붙인다.
 *   ml · g 품목 → '추정 4.3팩', 개 품목 → '추정 117개'(정수 반올림), 초기 재고 없음 → '수량 모름'
 */
export function stockQtyText(row) {
  const parts = stockQtyParts(row)
  return parts ? `추정 ${parts.main}` : '수량 모름'
}

/**
 * 수량은 핵심 단위 하나만 보여 준다: 개(EA) 품목은 개 그대로, ml · g 품목은 구매 단위(팩 · 봉 · 병 · 박스 …, 소수 첫째 자리)
 *   { main: '4.3팩', sub: null } · { main: '117개', sub: null } · 모름 null. sub 는 화면 모양을 유지하려고 남긴 칸이다 (늘 null)
 *   포장 규격이 없는 예전 품목은 ml · g 그대로
 */
export function stockQtyParts(row) {
  if (row?.estimatedQty === null || row?.estimatedQty === undefined) return null
  return { main: coreQtyText(row.estimatedQty, row, 3), sub: null }
}

/**
 * 관리 단위 수량 → 그 품목의 핵심 단위 글자 (개 품목은 정수로 반올림, ml · g 품목은 구매 단위 소수 첫째 자리).
 * baseDigits: 포장 규격이 없는 ml · g 품목의 소수 자릿수. 개 품목은 117.086개처럼 보이지 않게 늘 정수 (#567)
 */
function coreQtyText(qty, row, baseDigits) {
  if (row.unit === 'EA') return formatQty(Math.round(Number(qty)) || 0, row.unit) // || 0: -0개 방지
  if (!hasPack(row)) return formatQty(qty, row.unit, baseDigits)
  return `${formatNumber(toPackCount(qty, row.packSize), 1)}${row.purchaseUnit}`
}

/** 관리 단위 수량(입고 예정 등) → 추정 재고와 같은 핵심 단위 글자. 예) 휘핑크림 4000g · 1팩 1000g → '4팩' */
export function itemQtyText(qty, row) {
  return coreQtyText(qty, row, 3)
}

/**
 * 검토 기준 · 목표 글자를 추정 재고와 같은 핵심 단위로, 정수로 반올림해서 (보기 쉽게. 서버 값 · 부족 판정은 그대로)
 *   예) 우유 3000 → '3팩', 원두 2500g · 1봉 1000g → '3봉', 컵 117.086 → '117개'. 값이 없으면 '기준 산정 전'
 */
export function rowThresholdText(qty, row) {
  if (qty === null || qty === undefined) return '기준 산정 전'
  if (row.unit === 'EA' || !hasPack(row)) return thresholdText(qty, row.unit)
  return `${formatNumber(Math.round(Number(qty) / Number(row.packSize)) || 0)}${row.purchaseUnit}` // || 0: -0 방지
}

/** 발주 검토 기준 · 목표 확보 수량 글자 (관리 단위, 정수로 반올림). 예) 157.55 → '158개', 1500.4g → '1,500g'. 값이 없으면 '기준 산정 전' */
export function thresholdText(qty, unit) {
  if (qty === null || qty === undefined) return '기준 산정 전'
  return formatQty(Math.round(Number(qty)) || 0, unit)
}

/**
 * 입력 환산 (frontend.md 재고 수량 입력): 구매 단위 수 × packSize + 관리 단위 수 → 관리 단위, 소수 셋째 자리.
 * 빈 칸은 0. 숫자가 아니거나 음수면 null (화면이 저장을 막는다)
 */
export function toBaseQty({ packs = '', base = '' } = {}, packSize) {
  const read = (text) => (text === '' || text === null || text === undefined ? 0 : Number(text))
  const packCount = read(packs)
  const baseCount = read(base)
  if (!Number.isFinite(packCount) || !Number.isFinite(baseCount) || packCount < 0 || baseCount < 0) return null
  const size = Number(packSize) > 0 ? Number(packSize) : 0
  return Math.round((packCount * size + baseCount) * 1000) / 1000
}

/** 관리 단위 입력 칸 정리: 숫자와 소수점 하나, 소수 셋째 자리까지 (서버 DECIMAL(19,3)) */
export function cleanDecimalInput(text) {
  const only = String(text ?? '').replace(/[^\d.]/g, '')
  const [whole, ...rest] = only.split('.')
  return rest.length === 0 ? whole : `${whole}.${rest.join('').slice(0, 3)}`
}

/**
 * 화면 일시 칸(datetime-local, step 1초) 값: 이 기기 시간대의 'YYYY-MM-DDTHH:mm:ss'.
 * 초를 자르지 않는다 — 분으로 자르면 초기 재고를 넣고 같은 분에 실사 · 폐기할 때
 * 기준점과 같은 시각(409) · 기준점 이전(400)으로 거절된다
 */
export function toLocalInputValue(date = new Date()) {
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/** 일시 칸 값 → 서버로 보낼 ISO 문자열 (UTC). 잘못된 값이면 null */
export function localInputToIso(value) {
  if (!value) return null
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? null : date.toISOString()
}

/** 장부 변동 글자: 부호를 붙인다 (+2,000ml / -18g) */
export function signedQty(qtyDelta, unit) {
  const number = Number(qtyDelta)
  if (!Number.isFinite(number)) return ''
  return `${number > 0 ? '+' : ''}${formatQty(number, unit)}`
}

/** 서버 시각(ISO) → '11월 30일 오후 4:50' (한국 시간). 올해가 아니면 '2025년 11월 24일 오전 6:00' */
export function formatStockTime(iso, now = new Date()) {
  if (!iso) return ''
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return ''
  const yearOf = (d) => d.toLocaleString('en-US', { timeZone: 'Asia/Seoul', year: 'numeric' })
  return date.toLocaleString('ko-KR', {
    timeZone: 'Asia/Seoul', ...(yearOf(date) === yearOf(now) ? {} : { year: 'numeric' }),
    month: 'long', day: 'numeric', hour: 'numeric', minute: '2-digit',
  })
}

/** 입고 예정 글자 (서버 incomingQty, 관리 단위): '입고 예정 +4팩'. 없으면 빈 글자 */
export const incomingText = (row) => (Number(row?.incomingQty) > 0 ? `입고 예정 +${itemQtyText(row.incomingQty, row)}` : '')

/** 재고 계산 기준 글자: '11월 30일 오후 4:50 실사 기준' / '초기 재고 입력 전' */
export function baseText(row) {
  if (!row?.baseAt) return '초기 재고 입력 전'
  return `${formatStockTime(row.baseAt)} ${COUNT_TYPE_LABEL[row.baseType] ?? ''} 기준`.replace(/\s+/g, ' ').trim()
}

// ---- 부족 기준(발주 검토 기준) 설정 · 근거 (#327) ----

export const REORDER_MODE_LABEL = { AUTO: '자동', MANUAL: '직접 지정' }

/** 받침에 맞는 조사 — g(그램)은 받침 있음, ml(밀리리터)은 받침 없음으로 읽는다. josa('3팩', '으로', '로') → '3팩으로' */
function josa(word, withBatchim, withoutBatchim, rieulAsVowel = false) {
  const code = word.charCodeAt(word.length - 1) - 0xac00
  const b = word.endsWith('g') ? 4 : code >= 0 && code <= 11171 ? code % 28 : 0
  return `${word}${b !== 0 && !(rieulAsVowel && b === 8) ? withBatchim : withoutBatchim}`
}
const ro = (w) => josa(w, '으로', '로', true)

/**
 * 기준값 옆 ⓘ 에 보여 줄 설명 { summary, notes }.
 *   summary: 왜 이 수량을 부족 기준으로 정했는지 한두 문장 (배송 · 여유 기간 동안 쓸 양으로 풀어 쓴다)
 *   notes: 사장님이 고칠 수 있는 것만 (배송 기간 가정 · 예측 없는 메뉴). 예측 버전 · 표본 · 계산 시각 같은 내부 값은 보여 주지 않는다
 * row = 재고 현황 줄(reorderMode) 또는 설정 응답(mode). 둘 다 reorderPoint · unit · policy 를 가진다. 수량은 추정 재고와 같은 핵심 단위
 */
export function reorderBasisExplain(row) {
  const mode = row?.reorderMode ?? row?.mode ?? 'AUTO'
  const p = row?.policy ?? null
  // 근거는 '예상 소모 + 대비분 = 기준' 계산을 보여 주므로 소수 첫째 자리까지 둔다 (정수로 반올림하면 합이 안 맞을 수 있다)
  const qty = (value) => (value === null || value === undefined ? '기준 산정 전' : coreQtyText(value, row ?? {}, 1))
  if (mode !== 'MANUAL' && (row?.reorderPoint === null || row?.reorderPoint === undefined)) {
    return { summary: POLICY_REASONS[p?.reason]?.hint ?? NOT_CALCULATED_HINT, notes: [] }
  }
  const point = qty(row.reorderPoint)
  if (mode === 'MANUAL') {
    const auto = p?.autoReorderPoint ?? row?.autoReorderPoint
    return { summary: `사장님이 직접 ${ro(point)} 정했어요.${auto === null || auto === undefined ? '' : ` 자동으로 계산하면 ${josa(qty(auto), '이에요', '예요')}.`}`, notes: [] }
  }
  // 예전 근거 모양(데모의 basis · dailyUsage 등)에는 보호 기간이 없다: 'null일'을 만들지 않게 기본 문장으로
  if (!p || p.reason || p.protectionDays === null || p.protectionDays === undefined) {
    return { summary: `${point} 이하로 남으면 부족으로 알려 드려요.`, notes: [] }
  }

  const lead = `${p.leadTimeDays}일${p.leadTimeSource === 'RECEIPTS' ? '(최근 입고 기준)' : ''}`
  const days = `${p.protectionDays}일(배송 ${lead} + 여유 ${p.bufferDays}일)`
  const extra = p.newMenuUse ? ` 신메뉴 몫 ${qty(p.newMenuUse)}도 더했어요.` : ''
  let summary
  if (p.method === 'FORECAST_ERROR') {
    summary = `지금 주문하면 ${days}을 버텨야 해요. 그동안 ${qty(p.expectedUse)}쯤 쓸 것으로 보고, 더 팔리는 날까지 대비해 ${josa(qty(p.errorP95), '을', '를')} 더해 ${ro(point)} 정했어요.`
  } else if (p.method === 'ACTUAL_USAGE') {
    summary = `지금 주문하면 ${days}을 버텨야 해요. 지난 기록에서 이 기간에 많이 쓴 편이 ${josa(qty(p.actualUseP95), '이라서', '라서')} ${ro(point)} 정했어요.`
  } else if (p.method === 'EARLY_MAX_USE') {
    summary = `판매 기록이 ${p.salesDays}일뿐이라, 하루에 가장 많이 쓴 ${ro(qty(p.maxDailyUse))} ${days}을 버틸 만큼 잡아 ${ro(point)} 정했어요.`
  } else if (p.method === 'OWNER_ESTIMATE') {
    summary = `판매 기록이 아직 적어서, 사장님이 넣은 하루 ${qty(p.expectedDailyUse)}에 여유 ${p.safetyFactor}배를 두고 ${days}을 버틸 만큼 잡아 ${ro(point)} 정했어요.`
  } else {
    summary = `${days} 동안 쓸 양을 생각해 ${ro(point)} 정했어요.`
  }

  const notes = []
  if (p.leadTimeSource === 'DEFAULT') notes.push('배송 기간을 몰라 1일로 가정했어요. 품목 수정에서 넣으면 더 정확해져요.')
  if (p.missingMenus?.length) notes.push(`판매 예측이 없는 메뉴 ${p.missingMenus.length}개는 빠져 있어요. 메뉴에 하루 예상 판매량을 넣으면 반영해요.`)
  return { summary: summary + extra, notes }
}

/** 하루 예상 사용량 입력(팩 + 관리 단위) → 관리 단위. 비었으면 null, 0 이하 · 잘못된 값이면 NaN (서버는 0 보다 큰 값만 받는다) */
export function expectedDailyUseValue(expected, item) {
  const empty = !expected || ((expected.packs ?? '') === '' && (expected.base ?? '') === '')
  if (empty) return null
  const value = toBaseQty(expected, item?.packSize)
  return value === null || value <= 0 ? NaN : value
}

/**
 * 부족 기준 저장 본문 (PUT reorder-setting). 직접 지정 수량은 구매 단위(팩) + 관리 단위 입력을 관리 단위로 바꾼다 (toBaseQty).
 * 자동이면 수량을 보내지 않는다. 직접 지정인데 수량이 비었거나 잘못됐으면 null (화면이 저장을 막는다).
 * 하루 예상 사용량(expected)은 모드와 관계없이 보낸다 (통째로 바꾸는 PUT: 안 보내면 지워진다). 잘못된 값이면 null
 */
export function reorderSettingBody({ mode, bufferDays, qty, expected, orderCycleDays }, item) {
  const expectedDailyUse = expectedDailyUseValue(expected, item)
  if (Number.isNaN(expectedDailyUse)) return null
  const cycle = orderCycleDays === undefined ? {} : { orderCycleDays }   // 주문 주기 (목표 = 배송 + 이 값 일 치). 모드와 관계없이 보낸다
  if (mode !== 'MANUAL') return { mode, bufferDays, manualReorderPoint: null, expectedDailyUse, ...cycle }
  const empty = !qty || ((qty.packs ?? '') === '' && (qty.base ?? '') === '')
  const value = empty ? null : toBaseQty(qty, item?.packSize)
  return value === null ? null : { mode, bufferDays, manualReorderPoint: value, expectedDailyUse, ...cycle }
}

/**
 * 재고 관리 위 한 줄 요약 — 부족 품목 이름 3개까지 + 개수
 *   1~3개는 이름만, 4개 이상은 3개 + 개수
 *   예) '현재 우유, 원두 재고가 부족해요' · '현재 우유, 원두, 딸기청 등 4개의 재고가 부족해요'
 */
export function shortageSummaryText(rows = []) {
  const names = rows.map((row) => row.name)
  if (names.length === 0) return '지금 부족한 재고는 없어요'
  if (names.length <= 3) return `현재 ${names.join(', ')} 재고가 부족해요`
  return `현재 ${names.slice(0, 3).join(', ')} 등 ${names.length}개의 재고가 부족해요`
}

/**
 * AI 발주 추천 팝업의 예상 금액 = 추천 수량(구매 단위) × 단가(1 구매 단위). 배송비 빼고, 원 단위 반올림.
 * 주요 거래처 · 단가가 없거나 추천 수량이 0 이하면 null (계산하지 않는다)
 */
export function orderEstimate({ supplierId, orderQty } = {}, packPrice) {
  const qty = Number(orderQty)
  const price = Number(packPrice)
  if (!supplierId || orderQty === null || orderQty === undefined || packPrice === null || packPrice === undefined) return null
  if (!Number.isFinite(qty) || !Number.isFinite(price) || qty <= 0 || price < 0) return null
  return Math.round(qty * price)
}

/**
 * AI 발주 추천에서 체크해 주문할 수 있는 줄 = 발주 신청이 건너뛰지 않는 품목 (서버 PurchaseSuggestService.start 와 같은 조건)
 *   주요 거래처가 있고, 단골 가게(MANUAL)는 구매 수량(orderQty) > 0, 쇼핑몰(BROWSER) · 연동(API)은 필요량(needQty) > 0
 *   쇼핑몰 · 연동은 포장 규격이 없어 구매 수량이 null 이어도 필요량만 있으면 주문할 수 있다
 */
export function isOrderableLine(line) {
  const need = line?.need
  if (!line?.supplierId || !need) return false
  const positive = (value) => value !== null && value !== undefined && Number.isFinite(Number(value)) && Number(value) > 0
  return need.orderChannel === 'MANUAL' ? positive(need.needQty) && positive(need.orderQty) : positive(need.needQty)
}

/**
 * AI 발주 추천 팝업 위 공급처 탭 — 등록한 거래처마다 그 거래처가 주요 거래처인 부족 품목을 모은다.
 *   lines: [{ supplierId, supplierName, need }] · suppliers: 이 매장 거래처 [{ id, name, orderChannel }] (이름 순)
 *   → [{ key, supplierId, supplierName, orderChannel, lines }]
 *   순서: 부족 품목이 있는 거래처(거래처 목록 순) → 없는 거래처 → 주요 거래처 없는 품목 한 묶음(있을 때만, key 'none')
 *   거래처 목록에 없는 거래처(목록을 못 읽음 · 방금 바뀜)의 품목은 발주 필요량의 이름으로 탭을 만든다
 */
export function supplierTabs(lines = [], suppliers = []) {
  const tabs = new Map()
  const add = (supplierId, supplierName, orderChannel) => {
    if (!tabs.has(supplierId)) tabs.set(supplierId, { key: String(supplierId), supplierId, supplierName, orderChannel: orderChannel ?? null, lines: [] })
    return tabs.get(supplierId)
  }
  for (const supplier of suppliers) add(supplier.id, supplier.name, supplier.orderChannel)
  const none = { key: 'none', supplierId: null, supplierName: null, orderChannel: null, lines: [] }
  for (const line of lines) {
    if (!line.supplierId) none.lines.push(line)
    else add(line.supplierId, line.supplierName, line.need?.orderChannel).lines.push(line)
  }
  const all = [...tabs.values()]
  return [...all.filter((tab) => tab.lines.length), ...all.filter((tab) => !tab.lines.length), ...(none.lines.length ? [none] : [])]
}
