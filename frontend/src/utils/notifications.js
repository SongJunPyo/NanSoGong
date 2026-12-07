// 헤더 알림 (홈 종 버튼): 결정 전 운영 제안 · 알림(GET …/agent/suggestions)을 알림 패널 한 줄로 바꾼다.
// 읽음은 이 브라우저에만 남긴다 (회원 · 매장별). 제안 번호는 버전마다 달라서, 알림이 새 버전이 되면 다시 읽지 않음으로 뜬다.
// 지움: 재고 알림(STOCK_ALERT)은 서버에 확인(ACKNOWLEDGED)으로 보낸다 (#404, 다른 기기에서도 사라진다).
//   발주 · 쿠폰 · 메뉴 · 데이터 보완 제안은 각자 결정 화면이 있어서 이 브라우저에서만 숨긴다.

export const SEVERITY_BY_URGENCY = { URGENT: 'urgent', WARNING: 'warning', NORMAL: 'normal' }

// 알림을 누르면 가는 곳. 재고 알림은 품목 · 실사로, 나머지는 각 제안 화면의 첫 쪽으로 (제안 한 건 화면은 아직 목업)
const TYPE_LINKS = {
  PURCHASE: '/orders/recommendation',
  COUPON: '/promotions',
  MENU: '/menu/recommendations',
  DATA_FIX: '/settings/integrations/pos-menus',   // 지금 데이터 보완 제안은 POS 새 메뉴 연결뿐
}

/** 주간 재고 정비 알림인가 (domain.md 주간 재고 정비 알림: STOCK_ALERT · payload.kind = WEEKLY_COUNT) */
export function isWeeklyCount(suggestion) {
  return suggestion.suggestionType === 'STOCK_ALERT' && suggestion.payload?.kind === 'WEEKLY_COUNT'
}

/**
 * 주간 정비 알림의 품목별 확인 여부. 알림이 생긴 뒤 실사(COUNT)를 등록한 품목은 확인한 것으로 본다.
 * stocks = 재고 현황 줄들. 아직 못 받았거나 실패해서 null 이면 known = false (확인 여부를 모른다: '0개 확인'으로 보이지 않게)
 */
export function weeklyProgress(suggestion, stocks) {
  const known = Array.isArray(stocks)
  const createdAt = new Date(suggestion.createdAt).getTime()
  const byId = new Map((stocks ?? []).map((row) => [row.itemId, row]))
  const items = (suggestion.payload?.items ?? []).map((line) => {
    const stock = byId.get(line.itemId)
    const done = known ? Boolean(stock && stock.baseType === 'COUNT' && new Date(stock.baseAt).getTime() >= createdAt) : null
    return { itemId: line.itemId, itemName: line.itemName, reason: line.reason, done }
  })
  return { known, items, done: known ? items.filter((item) => item.done).length : null, total: items.length }
}

export function notificationLink(suggestion, progress) {
  if (isWeeklyCount(suggestion)) {
    if (!progress?.total) return '/inventory'
    if (!progress.known) return '/inventory/adjust'   // 어느 품목을 셌는지 모르면 실사 화면에서 직접 고른다
    const next = progress.items.find((item) => !item.done)
    return next ? `/inventory/adjust?item=${next.itemId}` : '/inventory'
  }
  if (suggestion.suggestionType === 'STOCK_ALERT') {
    return suggestion.payload?.itemId ? `/inventory/items/${suggestion.payload.itemId}` : '/inventory'
  }
  return TYPE_LINKS[suggestion.suggestionType] ?? '/'
}

/**
 * 예) "원두 · 우유 · 컵 · 3개 중 1개 확인" (셀 품목이 없으면 서버 요약 그대로).
 * 재고를 못 받았으면 "… · 확인 상태를 불러오는 중이에요" / 실패면 "… · 확인 상태를 불러오지 못했어요"
 */
export function weeklyDescription(suggestion, progress, { stocksError = false } = {}) {
  if (!progress.total) return suggestion.summary ?? ''
  const names = progress.items.map((item) => item.itemName).join(' · ')
  const more = suggestion.payload?.candidateCount > progress.total ? ` 외 ${suggestion.payload.candidateCount - progress.total}개` : ''
  if (!progress.known) return `${names}${more} · ${stocksError ? '확인 상태를 불러오지 못했어요' : '확인 상태를 불러오는 중이에요'}`
  return progress.done === progress.total
    ? `${names}${more} · ${progress.total}개 모두 확인했어요`
    : `${names}${more} · ${progress.total}개 중 ${progress.done}개 확인`
}

/**
 * 재고 부족 알림 제목에 색(긴급도)의 이유를 붙인다 (#567). 서버 제목은 긴급 · 주의 모두 "우유 재고 부족"이라 왜 빨강 · 노랑인지 몰랐다.
 *   URGENT  → "우유 재고 부족 · 도착 전에 떨어져요" (지금 주문해도 도착 전 · 도착날에 바닥, domain.md 재고 부족 알림)
 *   WARNING → "우유 재고 부족 · 주문할 때예요" (발주 검토 기준 이하)
 *   "재고 없음"(재고 0) · 주간 정비 알림 · 다른 제안은 서버 제목 그대로
 */
export function stockAlertTitle(suggestion) {
  const title = suggestion.title ?? ''
  if (suggestion.suggestionType !== 'STOCK_ALERT' || isWeeklyCount(suggestion) || !title.endsWith('재고 부족')) return title
  if (suggestion.urgency === 'URGENT') return `${title} · 도착 전에 떨어져요`
  if (suggestion.urgency === 'WARNING') return `${title} · 주문할 때예요`
  return title
}

/**
 * 제안 한 건 → 알림 패널 한 줄 { id, severity, title, description, createdAt, to, read }.
 * stocks = 재고 현황 줄들 (모르면 null), stocksError = 재고 조회가 실패했는지
 */
export function toNotification(suggestion, { readIds = [], stocks = null, stocksError = false } = {}) {
  const weekly = isWeeklyCount(suggestion)
  const progress = weekly ? weeklyProgress(suggestion, stocks) : null
  return {
    id: suggestion.suggestionId,
    severity: SEVERITY_BY_URGENCY[suggestion.urgency] ?? 'normal',
    title: stockAlertTitle(suggestion),
    description: weekly ? weeklyDescription(suggestion, progress, { stocksError }) : (suggestion.summary ?? ''),
    createdAt: suggestion.createdAt,
    to: notificationLink(suggestion, progress),
    read: readIds.includes(suggestion.suggestionId),
    stockAlert: suggestion.suggestionType === 'STOCK_ALERT',
  }
}

/**
 * 재고 알림 확인 결과 (Promise.allSettled 결과, ids 와 같은 순서) → 다시 보여 줄 번호.
 * 409(이미 결정 · 새 버전으로 바뀜) · 404(없음)는 서버 목록에서 이미 빠졌거나 곧 바뀌므로 다시 보이지 않는다.
 */
export function failedDecisionIds(ids, results) {
  return ids.filter((id, index) => {
    const result = results[index]
    return result?.status === 'rejected' && ![404, 409].includes(result.reason?.status)
  })
}

// ---- 읽음 · 지움 (이 브라우저에만) ----

export const EMPTY_NOTIFICATION_STATE = Object.freeze({ read: [], hidden: [] })

export function notificationStateKey(memberId, storeId) {
  return `nansogong.notifications.${memberId}.${storeId}`
}

/** 저장된 읽음 · 지움. 없거나 읽을 수 없으면 빈 상태 (사생활 보호 창 · 저장 차단에서도 화면은 그대로 돈다) */
export function loadNotificationState(storage, key) {
  try {
    const saved = JSON.parse(storage?.getItem(key) ?? 'null')
    const ids = (value) => (Array.isArray(value) ? value.filter((id) => Number.isInteger(id) || (typeof id === 'string' && /^weekly-sales:[1-9]\d*$/.test(id))) : [])
    return saved ? { read: ids(saved.read), hidden: ids(saved.hidden) } : EMPTY_NOTIFICATION_STATE
  } catch {
    return EMPTY_NOTIFICATION_STATE
  }
}

export function saveNotificationState(storage, key, state) {
  try {
    storage?.setItem(key, JSON.stringify(state))
  } catch {
    // 저장이 막혀도 이번 화면에서는 읽음이 유지된다
  }
}

/** 지금 목록에 없는 번호(닫힌 · 대체된 알림)는 버린다. 목록을 아직 모르거나 끝까지 못 읽었으면(null) 그대로 */
export function pruneNotificationState(state, currentIds) {
  if (!currentIds) return state
  const alive = new Set(currentIds)
  return { read: state.read.filter((id) => alive.has(id)), hidden: state.hidden.filter((id) => alive.has(id)) }
}


/** 알림 출처별로 완료된 목록만 정리한다. 한 조회의 실패가 다른 목록의 정리를 막지 않는다. */
export function pruneNotificationSources(state, currentIds, weeklyIds) {
  const savedIds = [...state.read, ...state.hidden]
  const isWeekly = (id) => typeof id === 'string' && /^weekly-sales:[1-9]\d*$/.test(id)
  return pruneNotificationState(state, [
    ...(currentIds ?? savedIds.filter((id) => !isWeekly(id))),
    ...(weeklyIds ?? savedIds.filter(isWeekly)),
  ])
}
