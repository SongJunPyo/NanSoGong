import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'

let server
let Assistant
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Assistant } = await server.ssrLoadModule('/src/components/assistant/AiFeatureAssistant.jsx'))
})
after(async () => { await server?.close() })

test('실제 홈 도우미 렌더러는 기본 문구·닫기·마스코트와 연결된 접근성 이름을 제공한다', () => {
  const html = renderToStaticMarkup(createElement(MemoryRouter, { initialEntries: ['/'] }, createElement(Assistant)))
  assert.match(html, /사장님, 오늘 필요한/)
  assert.match(html, /AI 기능을 골라보세요!/)
  assert.match(html, /aria-label="AI 도우미 말풍선 닫기"/)
  assert.match(html, /aria-expanded="true"/)
  assert.match(html, /ai-assistant-mascot\.png/)
})

test('금융 직접 진입의 실제 도우미 렌더러는 말풍선 없이 작은 마스코트만 표시한다', () => {
  const html = renderToStaticMarkup(createElement(MemoryRouter, { initialEntries: ['/finance'] }, createElement(Assistant)))
  assert.match(html, /aria-label="AI 기능 도우미 열기"/)
  assert.match(html, /aria-expanded="false"/)
  assert.doesNotMatch(html, /assistant-bubble|AI 기능을 골라보세요!/)
})
