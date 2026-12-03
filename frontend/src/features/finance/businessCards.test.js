import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { BUSINESS_CARDS, businessCardNeedsReview } from './businessCards.js'
import { won } from '../../lib/format.js'

const root = fileURLToPath(new URL('../../../', import.meta.url))
let server, Cards
const checked = BUSINESS_CARDS.map((card) => card.checkedOn).sort().at(-1)
const render = (today = checked) => renderToStaticMarkup(createElement(Cards, { today }))
before(async () => {
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Cards } = await server.ssrLoadModule('/src/features/finance/components/FinanceBusinessCards.jsx'))
})
after(async () => { await server?.close() })

test('각 상품의 조건·확인일·공식 링크가 동일 상품 안에서 연결되고 외부 링크 보호를 유지한다', () => {
  const html = render()
  const cards = [...html.matchAll(/<section\b[^>]*>([\s\S]*?)<\/section>/g)].map((match) => match[1])
  assert.equal(cards.length, BUSINESS_CARDS.length)
  for (const product of BUSINESS_CARDS) {
    const card = cards.find((value) => value.includes(product.name))
    assert.ok(card)
    assert.ok(card.includes(`href="${product.sourceUrl}"`))
    assert.ok(card.includes(product.linkLabel))
    assert.ok(card.includes(`<time dateTime="${product.checkedOn}">${product.checkedOn}</time>`))
    for (const fee of product.annualFees) assert.ok(card.includes(`${fee.label} ${fee.amount === 0 ? '없음' : `${won(fee.amount)}원`}`))
    for (const condition of product.exclusions) { assert.ok(card.includes(condition.label)); assert.ok(card.includes(condition.detail)) }
    for (const other of BUSINESS_CARDS.filter((value) => value.id !== product.id)) assert.ok(!card.includes(`href="${other.sourceUrl}"`))
  }
  for (const link of html.matchAll(/<a\b[^>]*>/g)) {
    assert.match(link[0], /target="_blank"/)
    assert.match(link[0], /rel="noopener noreferrer"/)
    assert.match(link[0], /referrerPolicy="no-referrer"/)
    assert.doesNotMatch(link[0], /[?&](?:storeId|memberId|token|amount)=/)
  }
})

test('기본·추가 적립 제외와 앱 신청을 구분하고 서비스 안의 신청서·발급 판정을 만들지 않는다', () => {
  const html = render()
  assert.match(html, /기본적립 제외/)
  assert.match(html, /국세·지방세/)
  assert.match(html, /무이자할부/)
  assert.match(html, /추가적립·실적 유의/)
  const kakao = BUSINESS_CARDS.find((card) => card.id === 'kakaobank-soho-check')
  assert.match(kakao.linkLabel, /앱 신청 방법/)
  assert.doesNotMatch(kakao.linkLabel, /온라인 신청/)
  assert.match(html, /개인별 추천이나 발급 가능 여부를 판단한 결과는 아니에요/)
  assert.match(html, /신청 전에 공식 상품설명서와 약관/)
  assert.doesNotMatch(html, /<form\b|<input\b|준비 중|예시 화면|\/benefit\/event\//)
})

test('확인일부터 30일 경계·유효하지 않은 확인일은 재확인을 안내한다', () => {
  assert.equal(businessCardNeedsReview('2026-12-03', '2027-01-01'), false)
  assert.equal(businessCardNeedsReview('2026-12-03', '2027-01-02'), true)
  assert.equal(businessCardNeedsReview('2026-02-30', '2026-12-03'), true)
  assert.equal(businessCardNeedsReview(undefined, '2026-12-03'), true)
  assert.equal(businessCardNeedsReview('2027-01-01', '2026-12-03'), true)
  const future = new Date(Date.parse(`${checked}T00:00:00Z`) + 30 * 86400000).toISOString().slice(0, 10)
  assert.match(render(future), /상품 정보 재확인이 필요해요/)
  assert.equal((render().match(/상품 정보 재확인이 필요해요/g) ?? []).length,
    BUSINESS_CARDS.filter((card) => businessCardNeedsReview(card.checkedOn, checked)).length)
})
