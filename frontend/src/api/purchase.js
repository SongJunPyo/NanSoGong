import { deliveries, orderRecommendation, orders } from '@/features/purchase/mock'
import { channelOf } from '@/features/purchase/channels'
import { request } from './client.js'
import { createPurchaseApi } from './purchase-server.js'

// 실제 서버 API: 거래처 (#189). 아래 발주 · 입고 함수는 아직 목업이다
export const purchaseApi = createPurchaseApi(request)

// 목업 기준일 (다른 목업과 같은 날). 재고는 실제 서버로 옮겨서(#178) 발주 목업은 재고 목업을 더 이상 바꾸지 않는다
const TODAY_KEY = '2026-11-26'

const TODAY_TEXT = `${Number(TODAY_KEY.slice(5, 7))}.${Number(TODAY_KEY.slice(8))}` // '11.26' (목업 기준일)

// 발주 · 입고 — 아직 API가 없어 화면용 목업으로 매장마다 상태를 따로 둔다
// 새로고침하면 초기화된다. 실제 API가 생기면 이 함수들을 request() 호출로 교체한다.
const stateByStore = new Map()

function stateFor(storeId) {
  if (!stateByStore.has(storeId)) {
    stateByStore.set(storeId, {
      orders: orders.map((order) => ({ ...order })),
      deliveries: deliveries.map((line) => ({ ...line, received: 0 })),
      requests: new Map(), // 입고 확정 · 발주 승인 요청 id → 결과 (같은 요청은 한 번만 반영)
      recommendation: { ...orderRecommendation, status: 'pending', approvedIds: [] }, // AI 발주 추천 (승인 대기 → 일부 승인 → 모두 승인)
    })
  }
  return stateByStore.get(storeId)
}

export async function getOrders(storeId) {
  return stateFor(storeId).orders.map((order) => ({ ...order, item: order.item && { ...order.item } }))
}

/**
 * AI 발주 추천 — 승인은 품목마다 따로 기록한다 (원두만 승인해도 우유는 그대로 승인 대기)
 *   approvedIds: 승인한 품목 · status: pending(하나도 안 함) | partial(일부) | approved(모두)
 */
export async function getRecommendation(storeId) {
  const { recommendation } = stateFor(storeId)
  return { ...recommendation, approvedIds: [...recommendation.approvedIds], items: recommendation.items.map((item) => ({ ...item })) }
}

/** 추천 품목 하나로 만든 발주의 id · 상세 주소 (발주 현황 카드 · 추천 화면이 같은 값을 쓴다) */
export const recOrderId = (itemId) => `o-rec-${itemId}`
export const recOrderPath = (itemId) => `/orders/${recOrderId(itemId)}`

const recStatus = (approvedIds, items) =>
  approvedIds.length === 0 ? 'pending' : items.every((item) => approvedIds.includes(item.id)) ? 'approved' : 'partial'

/**
 * 발주 승인 — 고른 품목만 발주 현황에 올린다
 *   앱에서 바로 전송되는 거래처(api)는 '전송 완료' + 재고의 '입고 예정', 직접 주문 채널(link)은 '직접 주문 필요'로 남긴다
 *   이미 승인한 품목은 다시 만들지 않는다. 고른 품목이 모두 이미 승인한 것이면 에러
 *   requestId: 화면을 열 때 한 번 만든 값. 두 번 눌러도 발주를 또 만들지 않는다 (중복 발주 방지)
 */
export function approveRecommendation(storeId, requestId, itemIds) {
  const state = stateFor(storeId)
  if (state.requests.has(requestId)) return state.requests.get(requestId)
  const run = (async () => {
    const rec = state.recommendation
    const asked = rec.items.filter((item) => itemIds.includes(item.id))
    if (!asked.length) throw new Error('발주할 품목을 하나 이상 골라 주세요.')
    const picked = asked.filter((item) => !rec.approvedIds.includes(item.id))
    if (!picked.length) throw new Error('이미 승인한 품목이에요. 발주 현황에서 진행 상황을 확인해 주세요.')
    const created = []
    for (const item of picked) {
      const direct = channelOf(item).kind === 'api'
      created.push({
        id: recOrderId(item.id),
        title: `${item.product} × ${item.qty.toLocaleString('ko-KR')}`,
        sub: `${TODAY_TEXT} · ${item.supplier} · ${item.arrive} 도착 예정`,
        status: direct ? '전송 완료' : `${channelOf(item).label} 주문 필요`,
        tone: direct ? 'blue' : 'warn',
        to: recOrderPath(item.id), // 발주 상세 — 직접 주문 채널은 여기서 주문하기 · 내역 등록으로 이어진다
        group: direct ? 'progress' : 'issue',
        approvedAt: TODAY_TEXT,
        item: { ...item }, // 상세 화면 · 직접 주문 등록이 쓰는 주문 조건 사본
      })
    }
    state.orders = [...created, ...state.orders]
    // 거래처에 보낸 발주는 바로 입고 확인 대상이 된다 (발주 현황 카드의 [입고 확인])
    for (const order of created) if (order.group === 'progress') state.deliveries.push(deliveryLine(order.id, order.item, order.item.qty))
    const approvedIds = [...rec.approvedIds, ...picked.map((item) => item.id)]
    state.recommendation = { ...rec, approvedIds, status: recStatus(approvedIds, rec.items) }
    return { created: created.length, orderIds: created.map((order) => order.id) }
  })()
  state.requests.set(requestId, run)
  run.catch(() => state.requests.delete(requestId))
  return run
}

/**
 * 재고 화면 발주안 주문 (목업) — 부족 품목의 발주안(공급처 · 단가 · 사장님이 고친 수량)으로 발주 현황에 발주를 올린다
 *   거래처 종류(kind)마다 상태가 다르다. 앱이 실제로 보내지 않은 주문을 '보냈다'고 하지 않는다
 *     online : '결제 대기' (실패·확인 필요) — 사장님이 쇼핑몰에서 결제하고 [결제했어요] (confirmStockOrder)
 *     store  : '직접 주문 필요' (실패·확인 필요) — 사장님이 전화로 주문하고 [주문했어요] (confirmStockOrder)
 *     api    : '주문 완료' (진행 중) — 연동 거래처. 바로 입고 확인 대상
 *   입고 줄은 주문을 마친 뒤에만 만든다. 실제 서버 발주 · 재고의 '입고 예정'은 바꾸지 않는다 (발주 실행 API 가 생기면 교체)
 *   상세 주소가 /orders/o-rec-… 라 발주 상세(OrderStatusPage)로 열리고, source: 'stock' 이면 StockOrderDetail 을 쓴다. 같은 requestId 는 한 번만 반영
 * @param plan { itemId, name, supplier, kind, phone(null 가능), payUrl(null 가능), unitPrice(null 가능), qty(구매 단위 정수), unit, leadTimeDays(null 가능) }
 */
export function requestStockOrder(storeId, requestId, plan) {
  const state = stateFor(storeId)
  if (state.requests.has(requestId)) return state.requests.get(requestId)
  const run = (async () => {
    if (!plan.supplier) throw new Error('주요 거래처를 먼저 정해 주세요.')
    if (!(plan.qty >= 1)) throw new Error('수량을 1 이상 입력해 주세요.')
    if (openStockOrder(state.orders, plan.itemId)) throw new Error('이 품목은 이미 진행 중인 발주가 있어요. 발주 현황에서 확인해 주세요.')
    const id = `o-rec-stock-${plan.itemId}-${state.orders.length + 1}`
    const arrive = plan.leadTimeDays === null || plan.leadTimeDays === undefined ? null : plan.leadTimeDays === 0 ? '오늘' : `${plan.leadTimeDays}일 뒤`
    const kind = STOCK_KINDS[plan.kind] ? plan.kind : 'store'
    const item = {
      id: `stock-${plan.itemId}`, product: plan.name, qty: plan.qty, unit: plan.unit, supplier: plan.supplier,
      price: plan.unitPrice === null ? null : plan.unitPrice * plan.qty, arrive: arrive ?? '미정',
    }
    const order = {
      id,
      title: `${plan.name} × ${plan.qty.toLocaleString('ko-KR')}${plan.unit}`,
      sub: `${TODAY_TEXT} · ${plan.supplier}${arrive ? ` · ${arrive} 도착 예정` : ''}`,
      to: `/orders/${id}`, approvedAt: TODAY_TEXT, item,
      source: 'stock', stockItemId: plan.itemId, kind, phone: plan.phone ?? null, payUrl: plan.payUrl ?? null,
      ...STOCK_KINDS[kind],
    }
    state.orders = [order, ...state.orders]
    if (order.ordered) state.deliveries.push(deliveryLine(id, item, plan.qty))
    return { orderId: id, status: order.status }
  })()
  state.requests.set(requestId, run)
  run.catch(() => state.requests.delete(requestId))
  return run
}

// 재고 화면 발주의 주문 전 상태 (kind 별) · 주문을 마친 상태
const STOCK_KINDS = {
  online: { status: '결제 대기', tone: 'warn', group: 'issue', ordered: false },
  store: { status: '직접 주문 필요', tone: 'warn', group: 'issue', ordered: false },
  api: { status: '주문 완료', tone: 'blue', group: 'progress', ordered: true },
}
const ORDERED = { status: '주문 완료', tone: 'blue', group: 'progress', ordered: true }

/** 이 품목의 아직 끝나지 않은 재고 화면 발주 (중복 발주를 막으려고). 없으면 null */
export const openStockOrder = (orderList, itemId) =>
  orderList.find((o) => o.source === 'stock' && o.stockItemId === Number(itemId) && o.group !== 'done') ?? null

/**
 * 재고 화면 발주의 주문 마침 — 사장님이 쇼핑몰에서 결제했거나(online) 전화로 주문했다(store)고 알려 준다
 *   '주문 완료'(진행 중)로 바꾸고 이때부터 입고 확인 대상이 된다. 같은 requestId 는 한 번만 반영
 */
export function confirmStockOrder(storeId, requestId, orderId) {
  const state = stateFor(storeId)
  if (state.requests.has(requestId)) return state.requests.get(requestId)
  const run = (async () => {
    const order = state.orders.find((o) => o.id === orderId)
    if (order?.source !== 'stock') throw new Error('발주를 찾을 수 없어요. 발주 현황에서 다시 열어 주세요.')
    if (order.ordered) throw new Error('이미 주문을 마친 발주예요.')
    state.orders = state.orders.map((o) => (o.id === orderId ? { ...o, ...ORDERED } : o))
    state.deliveries.push(deliveryLine(orderId, order.item, order.item.qty))
    return { orderId }
  })()
  state.requests.set(requestId, run)
  run.catch(() => state.requests.delete(requestId))
  return run
}

/**
 * 직접 주문 등록 — 쿠팡 등에서 사장님이 주문한 뒤 실제 내역을 남긴다 (26-1)
 *   발주를 '주문 완료'(진행 중)로 바꾸고 재고에 '입고 예정'을 남긴다. 같은 requestId 는 한 번만 반영
 * @param detail { qty, arrive }  실제 수량(구매 단위) · 도착 예정일 표시 문자열
 */
export function registerDirectOrder(storeId, requestId, orderId, detail) {
  const state = stateFor(storeId)
  if (state.requests.has(requestId)) return state.requests.get(requestId)
  const run = (async () => {
    const order = state.orders.find((o) => o.id === orderId)
    if (!order?.item) throw new Error('발주를 찾을 수 없어요. 발주 현황에서 다시 열어 주세요.')
    if (order.registered) throw new Error('이미 등록한 주문이에요.')
    const qty = Number(detail.qty) || order.item.qty
    const supplier = channelOf(order.item).label
    state.orders = state.orders.map((o) =>
      o.id !== orderId
        ? o
        : {
            ...o, registered: true, status: '주문 완료', tone: 'blue', group: 'progress',
            title: `${o.item.product} × ${qty.toLocaleString('ko-KR')}`,
            sub: `${o.approvedAt} · ${supplier} (직접 주문) · ${detail.arrive || o.item.arrive} 도착 예정`,
          },
    )
    state.deliveries.push(deliveryLine(orderId, order.item, qty))
    return { orderId }
  })()
  state.requests.set(requestId, run)
  run.catch(() => state.requests.delete(requestId))
  return run
}

/** 주문을 마친 발주의 입고 줄 (목업) — 소비기한은 입고 때 입력하지 않는 품목으로 둔다 */
const deliveryLine = (orderId, item, qty) => ({
  id: `d-${orderId}`, orderId, itemId: item.id, name: item.product, ordered: qty, expiresAt: null, received: 0,
})

/** 아직 다 받지 않은 입고 줄만 — remaining: 이번에 받을 수 있는 최대 수량 */
export async function getDeliveries(storeId) {
  return stateFor(storeId)
    .deliveries.map((line) => ({ ...line, remaining: line.ordered - line.received }))
    .filter((line) => line.remaining > 0)
}

/**
 * 입고 확정 — 품목별 받은 수량(got) 중 정상 수량(ok)만 재고에 더한다
 *   requestId: 화면을 열 때 한 번 만든 값. 같은 id 로 다시 오면(두 번 누름 · 재시도) 처음 결과를 그대로 돌려준다
 *   받은 만큼 발주 줄의 received 를 늘리고, 남은 수량은 재고의 '입고 예정'과 발주 상태(부분 입고)에 남긴다
 * @param lines [{ deliveryId, got, ok, expiresAt }]
 */
export function confirmDelivery(storeId, requestId, lines) {
  const state = stateFor(storeId)
  if (state.requests.has(requestId)) return state.requests.get(requestId)
  const run = (async () => {
    // 먼저 전부 검사하고, 하나라도 틀리면 아무것도 반영하지 않는다
    for (const line of lines) {
      const d = state.deliveries.find((x) => x.id === line.deliveryId)
      if (!d) throw new Error('이미 처리된 입고예요. 화면을 새로 불러와 주세요.')
      const remaining = d.ordered - d.received
      if (line.got > remaining) throw new Error(`${d.name}은 남은 수량(${remaining}개)보다 많이 받을 수 없어요.`)
      if (line.ok > line.got) throw new Error(`${d.name} 정상 수량이 받은 수량보다 많아요.`)
    }
    for (const line of lines) {
      const d = state.deliveries.find((x) => x.id === line.deliveryId)
      d.received += line.got
      const left = d.ordered - d.received
      state.orders = state.orders.map((order) =>
        order.id !== d.orderId
          ? order
          : left === 0
            ? { ...order, status: '입고 완료', tone: 'ok', group: 'done', sub: `${order.sub.split(' · ').slice(0, 2).join(' · ')} · ${TODAY_TEXT} 입고` }
            : { ...order, status: '부분 입고', tone: 'blue', group: 'progress', sub: `${order.sub.split(' · ').slice(0, 2).join(' · ')} · ${left}개 미입고` },
      )
    }
    return { received: lines.reduce((sum, line) => sum + line.ok, 0) }
  })()
  state.requests.set(requestId, run)
  // 실패한 요청은 같은 id 로 다시 시도할 수 있게 지운다 (반영된 것이 없으니)
  run.catch(() => state.requests.delete(requestId))
  return run
}
