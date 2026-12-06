// 화면 확인용 목업 데이터 — Figma 'v1 디자인 (우리은행)' 예시 값
// 백엔드 API가 생기면 queries.js 에서 api.js 호출로 바꾸고 이 파일은 지운다

// 26-0 발주 현황
//   group : 탭 분류 — progress(진행 중) | done(완료) | issue(실패·확인 필요: 사장님이 손써야 함)
export const orders = [
  // 진행 중 발주는 inventory/mock 의 incoming 과 맞춘다 (재고 카드가 '입고 예정'으로 보여 중복 주문을 막는다)
  { id: 'o7', title: '뚜껑 × 300', sub: '11.25 · ○○유통 · 오늘 도착', status: '배송 중', tone: 'blue', to: '/orders/o1', group: 'progress' },
  {
    id: 'o2',
    title: '원두 1kg × 2',
    sub: '11.19 · △△로스터리',
    status: '재승인 필요',
    tone: 'amber',
    to: '/reapproval/o2',
    group: 'issue',
  },
  {
    id: 'o3',
    title: '컵 16oz × 500',
    sub: '11.19 · 쿠팡 (직접 주문)',
    status: '쿠팡 주문 필요',
    tone: 'warn',
    to: '/orders/o1',
    group: 'issue',
  },
  { id: 'o4', title: '휘낭시에 생지 × 40', sub: '11.24 · ○○유통 · 20개 오늘 도착', status: '부분 입고', tone: 'blue', to: '/orders/o1', group: 'progress' },
  { id: 'o1', title: '우유 1L × 10', sub: '11.19 · ○○유통 · 11.20 입고', status: '입고 완료', tone: 'ok', to: '/orders/o1', group: 'done' },
  { id: 'o5', title: '원두 1kg × 2', sub: '11.12 · △△로스터리 · 11.14 입고', status: '입고 완료', tone: 'ok', to: '/orders/o1', group: 'done' },
  { id: 'o6', title: '우유 1L × 12', sub: '11.10 · ○○유통 · 11.11 입고', status: '입고 완료', tone: 'ok', to: '/orders/o1', group: 'done' },
]

// 27 입고 확인 — 오늘 도착한 발주 줄 (orderId = 위 orders, itemId = inventory/mock 의 품목 · incoming 과 같은 값)
//   expiresAt: null 이면 소비기한이 없는 품목. 받은 수량(received)은 api/purchase.js 가 매장별로 관리한다
export const deliveries = [
  { id: 'd-o7', orderId: 'o7', itemId: 'lid', name: '뚜껑', ordered: 300, expiresAt: null },
  { id: 'd-o4', orderId: 'o4', itemId: 'financier', name: '휘낭시에', ordered: 20, expiresAt: '2026-12-01' },
]

// 24-4 결제 링크 · 24-5 결제 돌아오기 시연용 (#466). 🚨 [주문서 만들기] 서버 API(#408)가 생기면
// 발주 상세의 execution.result_summary(checkoutId · checkoutUrl · checkoutExpiresAt · totalAmount)로 바꾼다
export const checkout = {
  purchaseOrderId: 'demo',
  supplierName: '새벽곳간',
  checkoutId: 'CHK-DEMO-0001',
  checkoutUrl: 'https://example.com/checkout/CHK-DEMO-0001',
  checkoutExpiresAt: new Date(Date.now() + 30 * 60 * 1000).toISOString(), // 주문서는 30분 뒤 만료 (#457 결정 1)
  itemsAmount: 238000,
  shippingFee: 3000,
  totalAmount: 241000,
  lines: [{ itemName: '원두', productName: '산토스 원두 1kg', qty: 10 }],
}
