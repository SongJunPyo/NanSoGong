import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'

const root = fileURLToPath(new URL('../../../', import.meta.url))
let server
let Cards

before(async () => {
  server = await createServer({
    configFile: false, root, plugins: [react()],
    resolve: { alias: { '@': `${root}/src` } },
    server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom',
  })
  ;({ default: Cards } = await server.ssrLoadModule('/src/features/finance/components/FinanceBusinessCards.jsx'))
})

after(async () => { await server?.close() })

test('상품 안내에서 각 상품의 공식 신청 경로까지 다른 카드와 섞이지 않고 연결한다', () => {
  const html = renderToStaticMarkup(createElement(Cards))
  const cards = [...html.matchAll(/<section\b[^>]*>([\s\S]*?)<\/section>/g)].map((match) => match[1])
  assert.equal(cards.length, 2)
  const shinhan = cards.find((card) => card.includes('신한카드 Biz Plan'))
  const kakao = cards.find((card) => card.includes('카카오뱅크 개인사업자 체크카드'))
  assert.match(shinhan, /href="https:\/\/www\.shinhancard\.com\/pconts\/html\/card\/apply\/credit\/1230483_2207\.html"/)
  assert.match(kakao, /href="https:\/\/www\.kakaobank\.com\/products\/sohoCheckCard"/)
  assert.doesNotMatch(shinhan, /www\.kakaobank\.com/)
  assert.doesNotMatch(kakao, /www\.shinhancard\.com/)
  for (const card of cards) {
    assert.match(card, /상품 확인·신청하기/)
    assert.match(card, /공식 사이트 · 새 창/)
    assert.match(card, /<time dateTime="2026-12-03">2026-12-03<\/time>/)
  }
  for (const link of html.matchAll(/<a\b[^>]*>/g)) {
    assert.match(link[0], /target="_blank"/)
    assert.match(link[0], /rel="noopener noreferrer"/)
    assert.match(link[0], /referrerPolicy="no-referrer"/)
    assert.doesNotMatch(link[0], /[?&](?:storeId|memberId|token|amount)=/)
  }
})

test('연회비 없음과 유료 연회비를 구분하고 추가적립의 실적 제외·한도를 함께 안내한다', () => {
  const html = renderToStaticMarkup(createElement(Cards))
  assert.match(html, /국내전용 30,000원 · 해외겸용 33,000원/)
  assert.match(html, /국내전용·해외겸용 없음/)
  assert.match(html, /사업성 경비 업종에서 결제한 전체 금액은 전월 실적에서 제외/)
  assert.match(html, /전월 50만원 이상 월 1만/)
  assert.match(html, /실적 조건 없이 1만원/)
  assert.match(html, /세금·사회보험료·전기·가스 등 공과금은 캐시백과 전월 실적에서 제외/)
})

test('카카오뱅크 앱 신청 조건과 개인별 추천·발급 판정이 아님을 밝히고 서비스 내 신청서를 만들지 않는다', () => {
  const html = renderToStaticMarkup(createElement(Cards))
  assert.match(html, /카카오뱅크 개인사업자 계좌가 필요/)
  assert.match(html, /카카오뱅크 앱에서 신청/)
  assert.match(html, /개인별 추천이나 발급 가능 여부를 판단한 결과는 아니에요/)
  assert.match(html, /신청 전에 공식 상품설명서와 약관/)
  assert.doesNotMatch(html, /<form\b|<input\b|준비 중|예시 화면/)
})
