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
  ENOUGH: { label: '여유', hint: '', mark: '○', badge: 'bg-surface-muted text-[#4B5563]', bar: 'bg-[#9CA3AF]', order: 4 },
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
  { key: 'check', label: '확인 필요', statuses: ['CHECK_NEEDED'] },
]

export const UNIT_LABEL = { G: 'g', ML: 'ml', EA: '개' }
/** 품목 등록 화면의 고르는 값. 서버에 다른 값이 있으면 화면이 그 값도 보여 준다 */
export const ITEM_UNITS = Object.entries(UNIT_LABEL).map(([value, label]) => ({ value, label }))
export const ITEM_CATEGORIES = ['유제품', '원두', '시럽 · 소스', '포장재', '디저트', '기타']
export const PACK_LABELS = ['팩', '봉', '병', '박스', '개']
export const ITEM_TYPE_LABEL = { INGREDIENT: '원재료', PACKAGING: '포장재' }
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
 *   ml · g 품목 → '추정 4.3팩', 개 품목 → '추정 117개', 초기 재고 없음 → '수량 모름'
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

/** 관리 단위 수량 → 그 품목의 핵심 단위 글자 (개 품목은 개, ml · g 품목은 구매 단위 소수 첫째 자리). baseDigits: 개 · 포장 없음일 때 소수 자릿수 */
function coreQtyText(qty, row, baseDigits) {
  if (row.unit === 'EA' || !hasPack(row)) return formatQty(qty, row.unit, baseDigits)
  return `${formatNumber(toPackCount(qty, row.packSize), 1)}${row.purchaseUnit}`
}

/** 검토 기준 · 목표 글자를 추정 재고와 같은 핵심 단위로. 예) 우유 3000 → '3팩', 컵 117.086 → '117.1개'. 값이 없으면 '기준 산정 전' */
export function rowThresholdText(qty, row) {
  return qty === null || qty === undefined ? '기준 산정 전' : coreQtyText(qty, row, 1)
}

/** 발주 검토 기준 · 목표 확보 수량 글자 (보기 쉽게 소수 첫째 자리까지). 값이 없으면 '기준 산정 전' */
export function thresholdText(qty, unit) {
  return qty === null || qty === undefined ? '기준 산정 전' : formatQty(qty, unit, 1)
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

/** 재고 계산 기준 글자: '11월 30일 오후 4:50 실사 기준' / '초기 재고 입력 전' */
export function baseText(row) {
  if (!row?.baseAt) return '초기 재고 입력 전'
  return `${formatStockTime(row.baseAt)} ${COUNT_TYPE_LABEL[row.baseType] ?? ''} 기준`.replace(/\s+/g, ' ').trim()
}

// ---- 부족 기준(발주 검토 기준) 설정 · 근거 (#327) ----

export const REORDER_MODE_LABEL = { AUTO: '자동', MANUAL: '직접 지정' }

/** 'YYYY-MM-DD' → '11월 4일' */
function dayText(isoDate) {
  const [, month, day] = String(isoDate ?? '').split('-').map(Number)
  return month && day ? `${month}월 ${day}일` : ''
}

/**
 * 기준값 옆 ⓘ 에 보여 줄 근거 줄 [{ label, value }].
 * row = 재고 현황 줄(reorderMode) 또는 설정 응답(mode). 둘 다 reorderPoint · unit · policy 를 가진다.
 * 자동 기준을 정하지 못했고 직접 지정도 아니면 사유 한 줄만 준다
 */
export function reorderBasisLines(row) {
  const mode = row?.reorderMode ?? row?.mode ?? 'AUTO'
  const policy = row?.policy ?? null
  const unit = row?.unit
  const qty = (value) => formatQty(value, unit, 1)
  if (mode !== 'MANUAL' && (row?.reorderPoint === null || row?.reorderPoint === undefined)) {
    return [{ label: '기준 산정 전', value: POLICY_REASONS[policy?.reason]?.hint ?? NOT_CALCULATED_HINT }]
  }
  const lines = [{ label: '기준', value: `${REORDER_MODE_LABEL[mode] ?? mode} ${qty(row.reorderPoint)}` }]
  const auto = policy?.autoReorderPoint ?? row?.autoReorderPoint
  if (mode === 'MANUAL' && auto !== null && auto !== undefined) lines.push({ label: '자동 계산값', value: qty(auto) })
  if (!policy || policy.reason) return lines
  if (policy.protectionDays !== null && policy.protectionDays !== undefined) {
    const leadNote = LEAD_TIME_NOTE[policy.leadTimeSource] ?? ''
    lines.push({ label: '보호 기간', value: `배송 ${policy.leadTimeDays}일${leadNote} + 여유 ${policy.bufferDays}일 = ${policy.protectionDays}일` })
  }
  if (policy.leadTimeSource === 'DEFAULT') {
    lines.push({ label: '배송 기간', value: '몰라서 1일로 가정했어요. 거래처에 넣거나 입고가 쌓이면 바뀌어요' })
  } else if (policy.leadTimeSource === 'RECEIPTS') {
    lines.push({ label: '배송 기간', value: `최근 입고 ${policy.leadTimeOrderCount}번의 가운데 값이에요` })
  }
  if (policy.method === 'FORECAST_ERROR') {
    lines.push({ label: '예상 소모', value: qty(policy.expectedUse) })
    lines.push({ label: '예측 오차 95%', value: `+${qty(policy.errorP95)}` })
  } else if (policy.method === 'ACTUAL_USAGE') {
    lines.push({ label: '과거 실제 소모 95%', value: qty(policy.actualUseP95) })
  } else if (policy.method === 'EARLY_MAX_USE') {
    lines.push({ label: '하루 최대 소모', value: qty(policy.maxDailyUse) })
    lines.push({ label: '판매 기록', value: `${policy.salesDays}일 · 4주쯤 쌓이면 예측으로 계산해요` })
  } else if (policy.method === 'OWNER_ESTIMATE') {
    lines.push({ label: '하루 예상 사용량', value: `${qty(policy.expectedDailyUse)} × 여유 ${policy.safetyFactor}배` })
    lines.push({ label: '판매 기록', value: `${policy.salesDays}일 · 7일 쌓이면 실제 판매로 계산해요` })
  }
  if (policy.sampleCount) {
    const range = policy.sampleFrom && policy.sampleTo ? ` (${dayText(policy.sampleFrom)} ~ ${dayText(policy.sampleTo)} 시작)` : ''
    lines.push({ label: '표본', value: `${policy.sampleCount}개${range}` })
  }
  if (policy.forecastModelVersion) lines.push({ label: '예측 버전', value: policy.forecastModelVersion })
  if (policy.usageScope === 'BASE_RECIPE') lines.push({ label: '사용량 범위', value: '기본 레시피만 (옵션 · 주문 유형 사용량 미반영)' })
  if (policy.filledMenus?.length) {
    const parts = policy.filledMenus.map((m) => `하루 ${m.dailyQty}개(${FILL_SOURCE_LABEL[m.source] ?? m.source})`)
    lines.push({ label: '예측 없는 메뉴', value: `${parts.join(' · ')} × 1.5배로 채웠어요` })
  }
  if (policy.newMenuUse) lines.push({ label: '신메뉴 몫', value: `+${qty(policy.newMenuUse)}` })
  if (policy.missingMenus?.length) {
    const how = policy.method === 'ACTUAL_USAGE' ? ' (과거 실제 소모로 계산)' : ''
    lines.push({ label: '예측 없는 메뉴', value: `${policy.missingMenus.length}개${how} · 메뉴에 하루 예상 판매량을 넣으면 반영해요` })
  }
  if (policy.errorInSample) lines.push({ label: '참고', value: '과거 예측이 학습 기간과 겹쳐 오차가 작게 나올 수 있어요' })
  if (policy.calculatedAt) lines.push({ label: '계산 시각', value: formatStockTime(policy.calculatedAt) })
  return lines
}

/** 예측 없는 메뉴를 채운 값의 출처 (근거 filledMenus[].source) */
const FILL_SOURCE_LABEL = { SALES: '출시 후 최대 판매', OWNER: '사장님 예상' }

/** 배송 기간 출처 표시 (근거 leadTimeSource). 거래처에 넣은 값(MANUAL)은 따로 표시하지 않는다 */
const LEAD_TIME_NOTE = { DEFAULT: '(가정)', RECEIPTS: '(입고 기록)' }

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
export function reorderSettingBody({ mode, bufferDays, qty, expected }, item) {
  const expectedDailyUse = expectedDailyUseValue(expected, item)
  if (Number.isNaN(expectedDailyUse)) return null
  if (mode !== 'MANUAL') return { mode, bufferDays, manualReorderPoint: null, expectedDailyUse }
  const empty = !qty || ((qty.packs ?? '') === '' && (qty.base ?? '') === '')
  const value = empty ? null : toBaseQty(qty, item?.packSize)
  return value === null ? null : { mode, bufferDays, manualReorderPoint: value, expectedDailyUse }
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
 * 부족 품목 한눈에 보기의 예상 금액 = 추천 수량(구매 단위) × 단가(1 구매 단위). 배송비 빼고, 원 단위 반올림.
 * 주요 거래처 · 단가가 없거나 추천 수량이 0 이하면 null (계산하지 않는다)
 */
export function orderEstimate({ supplierId, orderQty } = {}, packPrice) {
  const qty = Number(orderQty)
  const price = Number(packPrice)
  if (!supplierId || orderQty === null || orderQty === undefined || packPrice === null || packPrice === undefined) return null
  if (!Number.isFinite(qty) || !Number.isFinite(price) || qty <= 0 || price < 0) return null
  return Math.round(qty * price)
}
