import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'

// 설정 > POS 서비스 연동의 금융 카드가 고정 목업이 아니라 서버 연동 상태를 그리는지 본다
let server, Card, authInitial, storeInitial, previousAuth, previousStore
const scope = { memberId: 981, sessionEpoch: 3, storeId: 982 }
const key = ['pos-menu', scope.memberId, scope.sessionEpoch, scope.storeId, 'finance-integrations']

before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Card } = await server.ssrLoadModule('/src/features/integration/components/FinanceIntegrationCard.jsx'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => { Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore; await server?.close() })

function render(integrations) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false, staleTime: Infinity } } })
  client.setQueryData(key, integrations)
  try {
    return renderToStaticMarkup(createElement(QueryClientProvider, { client }, createElement(MemoryRouter, null, createElement(Card))))
  } finally { client.clear() }
}
const entry = (status, lastSyncedAt = '2026-12-08T14:00:00Z') => ({ integrationId: 7, provider: 'OPEN_BANKING', status, lastSyncedAt })

test('연결됨: 마지막 수신 시각을 한국 시간으로 보이고 확인 불가 안내 · 다시 연결 버튼은 없다', () => {
  const html = render([entry('CONNECTED')])
  assert.ok(html.includes('연결됨'))
  assert.ok(html.includes('23:00 기준'))
  assert.doesNotMatch(html, /확인 불가|다시 연결|실패/)
})

test('오류 · 인증 만료: 상태와 확인 불가 안내를 보인다', () => {
  for (const [status, label] of [['ERROR', '오류'], ['EXPIRED', '인증 만료']]) {
    const html = render([entry(status)])
    assert.ok(html.includes(label), label)
    assert.ok(html.includes('확인 불가'), label)
  }
})

test('연동이 없거나 해제만 있으면 미연결', () => {
  for (const list of [[], [entry('DISCONNECTED')]]) {
    const html = render(list)
    assert.ok(html.includes('미연결'))
    assert.doesNotMatch(html, /연결됨/)
  }
})
