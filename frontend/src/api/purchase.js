import { deliveries, orders } from '@/features/purchase/mock'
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
      requests: new Map(), // 입고 확정 · 직접 주문 등록 요청 id → 결과 (같은 요청은 한 번만 반영)
    })
  }
  return stateByStore.get(storeId)
}

export async function getOrders(storeId) {
  return stateFor(storeId).orders.map((order) => ({ ...order, item: order.item && { ...order.item } }))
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
