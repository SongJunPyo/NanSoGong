import test from 'node:test'
import assert from 'node:assert/strict'
import { formatPhoneInput, isPhone, isWebUrl, leadTimeProblem, mallPickFrom, mallSearchUrl, nextPurchaseConfig, packFillFrom, parseLeadTime, orderMethodOf, shopFromUrl, shopNameFromUrl, supplierKind, telHref, withRo } from './orderMethod.js'

const setting = (over) => ({ itemId: 3, defaultSupplierId: 7, supplierName: null, orderChannel: null, contact: null, purchaseConfig: null, ...over })

test('거래처 종류: 쇼핑몰은 주문 방식 BROWSER 이거나 이름이 쿠팡 · 네이버 쇼핑', () => {
  assert.equal(supplierKind({ name: '쿠팡', orderChannel: 'BROWSER' }), 'online')
  assert.equal(supplierKind({ name: '쿠팡', orderChannel: 'MANUAL' }), 'online')   // 직접 발주가 이름으로 만든 쿠팡
  assert.equal(supplierKind({ name: '○○몰', orderChannel: 'BROWSER' }), 'online')
  assert.equal(supplierKind({ name: '한빛커피유통', orderChannel: 'API' }), 'api')
  assert.equal(supplierKind({ name: '동네우유상회', orderChannel: 'MANUAL' }), 'store')
  assert.equal(supplierKind(null), null)
})

test('주문 방법: 단골 가게는 전화번호, 쇼핑몰은 상품 주소 또는 검색', () => {
  assert.deepEqual(orderMethodOf(setting({ defaultSupplierId: null }), '우유'), { kind: 'none' })
  assert.deepEqual(orderMethodOf(null, '우유'), { kind: 'none' })
  assert.deepEqual(orderMethodOf(setting({ supplierName: '동네우유상회', orderChannel: 'MANUAL', contact: ' 010-1234-5678 ' }), '우유'),
    { kind: 'store', name: '동네우유상회', phone: '010-1234-5678' })
  assert.deepEqual(orderMethodOf(setting({ supplierName: '동네우유상회', orderChannel: 'MANUAL', contact: '  ' }), '우유'),
    { kind: 'store', name: '동네우유상회', phone: null })
  // 연동 거래처도 오프라인이라 단골 가게처럼 전화번호를 알려 준다
  assert.deepEqual(orderMethodOf(setting({ supplierName: '한빛커피유통', orderChannel: 'API', contact: '02-0000-1001' }), '우유'),
    { kind: 'store', name: '한빛커피유통', phone: '02-0000-1001' })
  assert.deepEqual(orderMethodOf(setting({ supplierName: '쿠팡', orderChannel: 'BROWSER',
    purchaseConfig: { productUrl: 'https://www.coupang.com/vp/products/1', searchKeyword: '무시' } }), '우유'),
  { kind: 'product', shop: '쿠팡', url: 'https://www.coupang.com/vp/products/1' })
})

test('주문 방법: 검색어가 없으면 품목명으로, 모르는 쇼핑몰은 검색 주소 없음', () => {
  const byName = orderMethodOf(setting({ supplierName: '쿠팡', orderChannel: 'BROWSER' }), ' 우유 1L ')
  assert.equal(byName.kind, 'search')
  assert.equal(byName.keyword, '우유 1L')
  assert.equal(byName.url, 'https://www.coupang.com/np/search?q=%EC%9A%B0%EC%9C%A0%201L')
  const byKeyword = orderMethodOf(setting({ supplierName: '네이버 쇼핑', orderChannel: 'BROWSER', purchaseConfig: { searchKeyword: '서울우유 1L' } }), '우유')
  assert.equal(byKeyword.keyword, '서울우유 1L')
  assert.match(byKeyword.url, /^https:\/\/search\.shopping\.naver\.com\//)
  assert.deepEqual(orderMethodOf(setting({ supplierName: '○○몰', orderChannel: 'BROWSER' }), '우유'),
    { kind: 'search', shop: '○○몰', keyword: '우유', url: null })
})

test('입력 확인: 전화번호 · 주소 · 쇼핑몰 짐작 · tel 링크', () => {
  for (const ok of ['02-123-4567', '010 1234 5678', '1588-1234', '(031) 123-4567', '+82 10-1234-5678']) assert.ok(isPhone(ok), ok)
  for (const bad of ['', '1234567', '010-1234-5678-9999', '전화 010-1234-5678', '010.1234.5678']) assert.ok(!isPhone(bad), bad)
  assert.ok(isWebUrl(' https://www.coupang.com/vp/products/1 '))
  assert.ok(!isWebUrl('www.coupang.com'))
  assert.ok(isWebUrl('HTTPS://www.coupang.com/vp/products/1'))
  assert.ok(!isWebUrl('FTP://www.coupang.com'))
  assert.ok(!isWebUrl('https://a b'))
  assert.equal(shopFromUrl('https://www.coupang.com/vp/products/1'), '쿠팡')
  assert.equal(shopFromUrl('https://m.coupang.com/vm/products/1'), '쿠팡')
  assert.equal(shopFromUrl('https://smartstore.naver.com/a/products/1'), '네이버 쇼핑')
  assert.equal(shopFromUrl('https://notcoupang.com/x'), null)
  assert.equal(shopFromUrl('쿠팡'), null)
  assert.equal(shopNameFromUrl('https://www.coupang.com/vp/products/1'), '쿠팡')
  assert.equal(shopNameFromUrl('https://www.kurly.com/goods/1'), 'kurly.com')
  assert.equal(shopNameFromUrl('https://mall.example.co.kr/p/1'), 'mall.example.co.kr')
  assert.equal(shopNameFromUrl('kurly.com/goods/1'), null)
  assert.equal(telHref('02-123-4567'), 'tel:021234567')
  assert.equal(telHref('+82 10-1234-5678'), 'tel:+821012345678')
})

test('받침에 맞는 (으)로', () => {
  assert.equal(withRo('우유 1L'), '우유 1L로')
  assert.equal(withRo('원두'), '원두로')
  assert.equal(withRo('식빵'), '식빵으로')
  assert.equal(withRo('서울우유 1팩'), '서울우유 1팩으로')
  assert.equal(withRo('케이블'), '케이블로')   // ㄹ 받침은 '로'
})

test('저장할 구매 설정: 다른 칸은 그대로, 거래처가 바뀌면 지정 상품을 지운다', () => {
  const previous = { productRef: 'P-1001', productUrl: 'https://shop.example.com/p/1', optionId: '1L', maxUnitPrice: 3,
    substitutes: { specs: ['1L'] } }
  assert.deepEqual(nextPurchaseConfig(previous, { supplierChanged: false, productUrl: ' https://www.coupang.com/vp/products/2 ', searchKeyword: '' }),
    { ...previous, productUrl: 'https://www.coupang.com/vp/products/2', searchKeyword: null })
  assert.deepEqual(nextPurchaseConfig(previous, { supplierChanged: true }), { maxUnitPrice: 3, substitutes: { specs: ['1L'] } })
  assert.deepEqual(nextPurchaseConfig(null, { supplierChanged: true, productUrl: '', searchKeyword: ' 우유 1L ' }),
    { productUrl: null, searchKeyword: '우유 1L' })
  assert.deepEqual(previous.productRef, 'P-1001')   // 읽은 값을 바꾸지 않는다
})

test('배송 기간: 0~365 정수, 비우면 모름(null)', () => {
  assert.equal(leadTimeProblem(''), '')
  assert.equal(leadTimeProblem(' 0 '), '')
  assert.equal(leadTimeProblem('365'), '')
  assert.notEqual(leadTimeProblem('366'), '')
  assert.notEqual(leadTimeProblem('1.5'), '')
  assert.notEqual(leadTimeProblem('-1'), '')
  assert.notEqual(leadTimeProblem('이틀'), '')
  assert.equal(parseLeadTime(''), null)
  assert.equal(parseLeadTime(' 2 '), 2)
  assert.equal(parseLeadTime('0'), 0)
})

test('쇼핑몰에서 찾아보기: 검색 주소에 고르기 표시와 돌아갈 주소를 붙인다', () => {
  const url = new URL(mallSearchUrl('https://saebyeok.example.com/', ' 우유 ', 'http://localhost:5173/inventory/items/7/edit?mallPick=1'))
  assert.equal(url.origin + url.pathname, 'https://saebyeok.example.com/search')
  assert.equal(url.searchParams.get('sword'), '우유')
  assert.equal(url.searchParams.get('pick'), '1')
  assert.equal(url.searchParams.get('return_url'), 'http://localhost:5173/inventory/items/7/edit?mallPick=1')
  assert.equal(mallSearchUrl(null, '우유', 'x'), null)
})

test('쇼핑몰에서 돌아온 상품: 아는 쇼핑몰 · 상품 번호만 받고 상품 주소는 쇼핑몰 주소로 만든다', () => {
  const malls = [{ mallKey: 'saebyeok', mallName: '새벽곳간', baseUrl: 'https://saebyeok.example.com' }]
  assert.deepEqual(
    mallPickFrom('?mallPick=1&mallKey=saebyeok&productRef=5100102&optionId=51001021&productName=%EC%9A%B0%EC%9C%A0&sellerName=%EC%83%88%EB%B2%BD%EA%B3%B3%EA%B0%84', malls),
    { mallKey: 'saebyeok', mallName: '새벽곳간', productRef: '5100102', optionId: '51001021', productName: '우유', sellerName: '새벽곳간',
      productUrl: 'https://saebyeok.example.com/goods/5100102', pack: { amount: null, unit: null, kind: null, price: null } })
  assert.equal(mallPickFrom('?mallPick=1', malls), null) // 취소하고 돌아옴
  assert.equal(mallPickFrom('?mallKey=other&productRef=1', malls), null)
  assert.equal(mallPickFrom('?mallKey=saebyeok&productRef=../x', malls), null)
})

test('구매 설정: 쇼핑몰에서 고른 상품은 상품 번호 · 옵션 · 주소를 함께 바꾼다', () => {
  const previous = { productRef: 'P-1', productUrl: 'https://a.example.com/1', optionId: 'O-1', maxUnitPrice: 3 }
  assert.deepEqual(
    nextPurchaseConfig(previous, { supplierChanged: true, productRef: '5100102', optionId: '51001021', productUrl: 'https://s.example.com/goods/5100102' }),
    { maxUnitPrice: 3, productRef: '5100102', optionId: '51001021', productUrl: 'https://s.example.com/goods/5100102' })
})

test('쇼핑몰에서 돌아온 상품: 용량 · 포장 · 가격은 아는 값만 받는다', () => {
  const malls = [{ mallKey: 'saebyeok', mallName: '새벽곳간', baseUrl: 'https://s.example.com' }]
  const ok = mallPickFrom('?mallKey=saebyeok&productRef=5100201&packAmount=1000&packUnit=g&packKind=bag&price=22000', malls)
  assert.deepEqual(ok.pack, { amount: 1000, unit: 'g', kind: 'bag', price: 22000 })
  const bad = mallPickFrom('?mallKey=saebyeok&productRef=5100201&packAmount=-1&packUnit=lb&packKind=can&price=1.5', malls)
  assert.deepEqual(bad.pack, { amount: null, unit: null, kind: null, price: null })
})

test('포장 규격 채우기: 새 품목은 관리 단위를 상품에 맞추고, 바꿀 수 없으면 다른 단위의 규격은 비운다', () => {
  const pack = { amount: 1000, unit: 'g', kind: 'bag', price: 22000 }
  assert.deepEqual(packFillFrom(pack, { unit: 'EA', unitLocked: false }), { unit: 'G', packSize: '1000', packLabel: '봉', packPrice: '22000' })
  assert.deepEqual(packFillFrom(pack, { unit: 'G', unitLocked: true }), { packSize: '1000', packLabel: '봉', packPrice: '22000' })
  assert.deepEqual(packFillFrom(pack, { unit: 'ML', unitLocked: true }), { mismatch: true, packLabel: '봉', packPrice: '22000' })
  assert.deepEqual(packFillFrom({ amount: null, unit: null, kind: null, price: 0 }, { unit: 'G', unitLocked: true }), { packPrice: '0' })
  assert.deepEqual(packFillFrom(null, { unit: 'G', unitLocked: true }), {})
})

test('전화번호는 치는 대로 - 를 넣는다 (#567)', () => {
  const cases = [
    ['010', '010'], ['0101', '010-1'], ['0101234', '010-123-4'], ['01012345678', '010-1234-5678'],
    ['010-1234-5678', '010-1234-5678'], ['010 1234 5678', '010-1234-5678'],
    ['02', '02'], ['021', '02-1'], ['021234567', '02-123-4567'], ['0212345678', '02-1234-5678'],
    ['0311234567', '031-123-4567'], ['03112345678', '031-1234-5678'], ['07012345678', '070-1234-5678'],
    ['15881234', '1588-1234'], ['1588', '1588'], ['050712345678', '0507-1234-5678'],
    ['010123456789999', '010-1234-56789'], ['', ''], ['+82 10-1234-5678', '+82 10-1234-5678'],
  ]
  for (const [input, expected] of cases) assert.equal(formatPhoneInput(input), expected, input)
  // 만든 번호는 저장 검사(isPhone)를 그대로 통과한다
  for (const done of ['02-123-4567', '010-1234-5678', '1588-1234', '0507-1234-5678']) assert.ok(isPhone(formatPhoneInput(done)))
})
