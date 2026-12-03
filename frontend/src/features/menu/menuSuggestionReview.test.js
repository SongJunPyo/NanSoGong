import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router-dom'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'

const root = fileURLToPath(new URL('../../../', import.meta.url))
let server
let Detail
let queryRoot

before(async () => {
  server = await createServer({
    configFile: false, root, plugins: [react()],
    resolve: { alias: { '@': `${root}/src` } },
    server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom',
  })
  ;({ MenuSuggestionReviewDetail: Detail } = await server.ssrLoadModule('/src/features/menu/components/MenuLinkedSuggestion.jsx'))
  // SSR은 getInitialState를 읽는다. 실제 로그인·매장 상태와 브라우저 저장소를 바꾸지 않는다.
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  const auth = useAuthStore.getInitialState()
  queryRoot = ['menu', auth.user?.memberId, auth.sessionEpoch, useStoreSelection.getInitialState().storeId]
})

after(async () => { await server?.close() })

function renderReview(prepare) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } })
  try {
    client.setQueryData([...queryRoot, 'suggestion-review', 501], {
      suggestionId: 501, suggestionType: 'MENU', workflowKey: 'menu-improve:menu:41',
    })
    prepare(client)
    return renderToStaticMarkup(createElement(QueryClientProvider, { client },
      createElement(MemoryRouter, null, createElement(Detail, { suggestionId: 501, storeId: 7 }))))
  } finally { client.clear() }
}

const exactDetail = {
  current: null, excludedReason: 'NO_RECIPE', evidence: {}, direction: '링크가 지정한 개선 방향',
  suggestedName: '정확한 버전의 메뉴', referencePrice: null, menuDeleted: false,
}

test('개선 목록이 비어 있어도 링크가 지정한 상세를 표시한다', () => {
  const html = renderReview((client) => {
    client.setQueryData([...queryRoot, 'improve-suggestions', 41], [])
    client.setQueryData([...queryRoot, 'improve-suggestion', 41, 501], exactDetail)
  })
  assert.match(html, /링크가 지정한 개선 방향/)
  assert.match(html, /정확한 버전의 메뉴/)
})

test('목록 캐시에 다른 버전만 있어도 연결한 버전을 다른 추천으로 대체하지 않는다', () => {
  const html = renderReview((client) => {
    client.setQueryData([...queryRoot, 'improve-suggestions', 41], [{ suggestionId: 502 }])
    client.setQueryData([...queryRoot, 'improve-suggestion', 41, 502], { ...exactDetail, direction: '다른 버전의 개선 방향' })
    client.setQueryData([...queryRoot, 'improve-suggestion', 41, 501], exactDetail)
  })
  assert.match(html, /링크가 지정한 개선 방향/)
  assert.doesNotMatch(html, /다른 버전의 개선 방향/)
})

test('연결한 상세 조회가 실패하면 오류를 표시하고 캐시의 다른 추천을 보여주지 않는다', () => {
  const html = renderReview((client) => {
    client.setQueryData([...queryRoot, 'improve-suggestions', 41], [{ suggestionId: 502 }])
    client.setQueryData([...queryRoot, 'improve-suggestion', 41, 502], { ...exactDetail, direction: '다른 버전의 개선 방향' })
    client.setQueryData([...queryRoot, 'improve-suggestion', 41, 501], exactDetail)
    client.getQueryCache().find({ queryKey: [...queryRoot, 'improve-suggestion', 41, 501], exact: true }).setState({
      data: undefined, status: 'error', error: new Error('연결한 추천을 찾을 수 없어요.'),
    })
  })
  assert.match(html, /role="alert"/)
  assert.match(html, /연결한 추천을 찾을 수 없어요/)
  assert.doesNotMatch(html, /다른 버전의 개선 방향/)
})
