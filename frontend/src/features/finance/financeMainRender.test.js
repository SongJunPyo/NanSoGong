import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { FUNDS_INPUT } from './fundsPlanModel.js'

// 자금 메인: 계좌 잔액만 예시이고 이번 주 입출금 · 맞춤 알림은 자금 계획 응답으로 계산하는지 본다
let server, Content, authInitial, storeInitial, previousAuth, previousStore
const scope = { memberId: 971, sessionEpoch: 4, storeId: 972 }
const today = '2026-12-07' // 월요일
const key = ['finance', 'funds-plan', scope.memberId, scope.sessionEpoch, scope.storeId, today, { ...FUNDS_INPUT, days: 30 }]

before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Content } = await server.ssrLoadModule('/src/features/finance/components/FinanceDemoContent.jsx'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => { Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore; await server?.close() })

function render(plan) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false, staleTime: Infinity } } })
  if (plan) client.setQueryData(key, plan)
  try {
    return renderToStaticMarkup(createElement(QueryClientProvider, { client }, createElement(MemoryRouter, null, createElement(Content, { today }))))
  } finally { client.clear() }
}

const plan = {
  through: '2027-01-05',
  undatedExpenses: 1,
  settlements: { overdueCount: 2, overdueAmount: 45000, entries: [{ date: '2026-12-08', channel: '신한', amount: 120000, count: 3 }, { date: '2026-12-15', channel: '카드 정산', amount: 999000, count: 9 }] },
  expenses: [
    { expenseId: 1, category: 'RENT', amount: 7000000, paymentDate: '2026-12-10', label: null, needsPaymentDate: false, suggestedDate: null },
    { expenseId: 3, category: 'FEE', amount: 33000, paymentDate: null, label: 'POS 월 이용료', needsPaymentDate: true, suggestedDate: null },
  ],
}

test('이번 주 입금 · 출금 예정은 응답의 이번 주 일정만 더하고 예시 잔액에서 빼 부족일을 알린다', () => {
  const html = render(plan)
  assert.ok(html.includes('6,420,000원'), '예시 잔액 합계')
  assert.ok(html.includes('120,000원'), '이번 주 입금 예정 (다음 주 15일 정산은 제외)')
  assert.ok(html.includes('7,000,000원'), '이번 주 출금 예정')
  assert.ok(html.includes('결제일이 정해지지 않은 비용 1건'))
  assert.ok(html.includes('입금 예정일이 지난 정산 2건(45,000원)'))
  assert.ok(html.includes('예정 잔액이 부족해요'), '642만 + 12만 − 700만 < 0')
  assert.doesNotMatch(html, /저장된 자금 기록/)
})

test('자금 계획을 아직 받지 못하면 0원으로 채우지 않는다', () => {
  const html = render(null)
  assert.ok(html.includes('…'))
  assert.doesNotMatch(html, /맞춤 자금 알림/)
})
