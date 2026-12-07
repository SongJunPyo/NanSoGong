// 화면 확인용 목업 데이터 — Figma 'v1 디자인 (우리은행)' 예시 값
// 백엔드 API가 생기면 queries.js 에서 api.js 호출로 바꾸고 이 파일은 지운다

// 26-0 발주 현황
//   group : 탭 분류 — progress(진행 중) | done(완료) | issue(실패·확인 필요: 사장님이 손써야 함)
export const orders = []

// 27 입고 확인 — 오늘 도착한 발주 줄 (orderId = 위 orders, itemId = inventory/mock 의 품목 · incoming 과 같은 값)
//   expiresAt: null 이면 소비기한이 없는 품목. 받은 수량(received)은 api/purchase.js 가 매장별로 관리한다
export const deliveries = []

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
