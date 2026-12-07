// 화면 확인용 목업 데이터 — Figma 'v1 디자인 (우리은행)' 예시 값
// 백엔드 API가 생기면 queries.js 에서 api.js 호출로 바꾸고 이 파일은 지운다

// 26-0 발주 현황
//   group : 탭 분류 — progress(진행 중) | done(완료) | issue(실패·확인 필요: 사장님이 손써야 함)
export const orders = []

// 27 입고 확인 — 오늘 도착한 발주 줄 (orderId = 위 orders, itemId = inventory/mock 의 품목 · incoming 과 같은 값)
//   expiresAt: null 이면 소비기한이 없는 품목. 받은 수량(received)은 api/purchase.js 가 매장별로 관리한다
export const deliveries = []
