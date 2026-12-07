// 주문 방법 (#189 · domain.md "거래처 · 품목 구매 설정" 10) — 품목의 주 거래처 + 구매 설정을 화면 글자 · 링크로 바꾼다.
//   단골 가게(MANUAL)  → 전화번호를 알려 준다
//   쇼핑몰(BROWSER)    → 상품 주소가 있으면 그 상품, 없으면 검색어(없으면 품목명)로 그 쇼핑몰 검색
//   연동 거래처(API)   → 오프라인 거래처라 단골 가게와 같이 전화번호를 알려 준다 (앱에서 보내는 주문은 발주 실행 기능에서)
//   제휴 쇼핑몰(새벽곳간 · 한바구니) → 모바일 화면은 "쇼핑몰에서 찾아보기"로 그 쇼핑몰에서 상품을 골라 온다 (mallSearchUrl · mallPickFrom)
// 쇼핑몰은 거래처 이름으로 알아본다 (쿠팡 · 네이버 쇼핑). 쇼핑몰 연동(integration_id)은 발주 실행 기능에서 잇는다.
import { CHANNELS } from '../purchase/channels.js'

/** 화면에서 고를 수 있는 쇼핑몰. name 이 거래처 이름이 된다 */
export const SHOPS = [CHANNELS.coupang, CHANNELS.naver].map((c) => ({ name: c.label, searchUrl: c.searchUrl }))

const shopOf = (name) => SHOPS.find((s) => s.name === name?.trim()) ?? null

/** 거래처 종류: 'online' 쇼핑몰 · 'api' 연동 거래처 · 'store' 단골 가게 (직접 주문) */
export function supplierKind(supplier) {
  if (!supplier) return null
  if (supplier.orderChannel === 'BROWSER' || shopOf(supplier.name)) return 'online'
  if (supplier.orderChannel === 'API') return 'api'
  return 'store'
}

/** 상품 주소의 사이트로 쇼핑몰 이름을 짐작한다 (붙여 넣으면 쇼핑몰을 자동으로 고르려고). 모르면 null */
export function shopFromUrl(url) {
  try {
    const host = new URL(url.trim()).hostname
    if (host === 'coupang.com' || host.endsWith('.coupang.com')) return CHANNELS.coupang.label
    if (host === 'naver.com' || host.endsWith('.naver.com')) return CHANNELS.naver.label
  } catch {
    // 주소가 아니면 짐작하지 않는다
  }
  return null
}

/**
 * 온라인 상품 주소로 정할 거래처 이름 — 쿠팡 · 네이버 쇼핑은 그 이름, 그 밖은 사이트 주소(www. 뺌). 주소가 아니면 null
 *   예) https://www.kurly.com/goods/1 → 'kurly.com'
 */
export function shopNameFromUrl(url) {
  const known = shopFromUrl(url)
  if (known) return known
  try {
    return new URL(url.trim()).hostname.replace(/^www\./, '') || null
  } catch {
    return null
  }
}

/** http · https 주소인지 (서버 검증과 같은 기준: 공백 없는 http(s)://…) */
// 서버 규칙과 같다: http · https, 대소문자 무관 (domain.md 거래처 · 품목 구매 설정 7)
export const isWebUrl = (text) => /^https?:\/\/\S+$/i.test(text.trim())

/** 전화번호로 볼 수 있는지: 숫자 8 ~ 12자리, 숫자 · 공백 · - · ( ) · + 만. 예) 02-123-4567, 010 1234 5678, 1588-1234 */
export function isPhone(text) {
  const value = text.trim()
  if (!/^[\d\s()+-]+$/.test(value)) return false
  const digits = value.replace(/\D/g, '').length
  return digits >= 8 && digits <= 12
}

/**
 * 전화번호 입력 칸에 치는 대로 - 를 넣는다 (#567). 숫자만 골라 다시 나눈다 (12자리까지).
 *   02-123-4567 · 02-1234-5678 · 010-1234-5678 · 031-123-4567 · 1588-1234 · 0507-1234-5678
 *   + 로 시작하는 국제 번호는 손대지 않는다
 */
export function formatPhoneInput(text) {
  const value = String(text ?? '')
  if (value.trim().startsWith('+')) return value
  const d = value.replace(/\D/g, '').slice(0, 12)
  const join = (...sizes) => {
    const parts = []
    let at = 0
    for (const size of sizes) {
      if (at >= d.length) break
      parts.push(d.slice(at, size ? at + size : undefined))
      at += size || d.length
    }
    return parts.join('-')
  }
  if (d.startsWith('02')) return d.length <= 9 ? join(2, 3, 0) : join(2, 4, 0)
  if (/^1[5-9]/.test(d) && d.length <= 8) return join(4, 0)
  if (d.startsWith('050') && d.length >= 12) return join(4, 4, 0)
  return d.length <= 10 ? join(3, 3, 0) : join(3, 4, 0)
}

/** tel: 링크 — 숫자와 맨 앞 + 만 남긴다 */
export const telHref = (phone) => `tel:${phone.trim().startsWith('+') ? '+' : ''}${phone.replace(/\D/g, '')}`

/** 받침에 맞는 '(으)로' — withRo('우유 1L') → '우유 1L로', withRo('원두') → '원두로', withRo('식빵') → '식빵으로' */
export function withRo(word) {
  const code = word.charCodeAt(word.length - 1) - 0xac00
  const batchim = code >= 0 && code <= 11171 ? code % 28 : 0
  return `${word}${batchim !== 0 && batchim !== 8 ? '으로' : '로'}`
}

/**
 * 품목 구매 설정(GET …/purchase-setting 응답) → 주문 방법
 *   { kind: 'none' }
 *   { kind: 'store', name, phone }          phone 이 null 이면 전화번호를 모른다. 연동 거래처(API)도 오프라인이라 같다
 *   { kind: 'product', shop, url }
 *   { kind: 'search', shop, keyword, url }  url 이 null 이면 검색 주소를 모르는 쇼핑몰
 */
export function orderMethodOf(setting, itemName) {
  if (!setting?.defaultSupplierId) return { kind: 'none' }
  const supplier = { name: setting.supplierName ?? '', orderChannel: setting.orderChannel }
  const kind = supplierKind(supplier)
  if (kind === 'api' || kind === 'store') return { kind: 'store', name: supplier.name, phone: setting.contact?.trim() || null }
  const config = setting.purchaseConfig ?? {}
  if (config.productUrl) return { kind: 'product', shop: supplier.name, url: config.productUrl }
  const keyword = config.searchKeyword?.trim() || itemName?.trim() || ''
  const shop = shopOf(supplier.name)
  return { kind: 'search', shop: supplier.name, keyword, url: shop && keyword ? shop.searchUrl(keyword) : null }
}

/**
 * 저장할 구매 설정. PUT 은 통째로 바꾸므로 읽은 설정(previous)의 다른 칸(가격 기준 · 대체 조건)은 그대로 두고
 * 화면이 다루는 칸(productRef · productUrl · optionId · searchKeyword)만 바꾼다.
 * 주 거래처가 바뀌면 지정 상품(productRef · productUrl · optionId)은 앞 거래처의 상품이라 지운다.
 * edits 에 없는 칸(undefined)은 바꾸지 않는다. 빈 글자는 지운다
 */
export function nextPurchaseConfig(previous, { supplierChanged, productRef, productUrl, optionId, searchKeyword }) {
  const config = { ...(previous ?? {}) }
  if (supplierChanged) {
    delete config.productRef
    delete config.productUrl
    delete config.optionId
  }
  if (productRef !== undefined) config.productRef = productRef.trim() || null
  if (productUrl !== undefined) config.productUrl = productUrl.trim() || null
  if (optionId !== undefined) config.optionId = optionId.trim() || null
  if (searchKeyword !== undefined) config.searchKeyword = searchKeyword.trim() || null
  return config
}

/**
 * 배송 기간 입력 (#118 보완: 주 거래처 배송 기간이 있어야 발주 검토 기준을 계산한다). 0 = 당일, 비우면 모름(null).
 * 서버 칸은 0~365 정수 (PurchaseSupplier.leadTimeDays)
 */
export function leadTimeProblem(text) {
  const t = String(text ?? '').trim()
  if (t === '') return ''
  return /^\d{1,3}$/.test(t) && Number(t) <= 365 ? '' : '0~365 사이 숫자로 입력해 주세요 (당일이면 0)'
}

/** 입력 글자 → 서버 값 (비우면 null). 잘못된 값은 leadTimeProblem 으로 먼저 막는다 */
export function parseLeadTime(text) {
  const t = String(text ?? '').trim()
  return t === '' ? null : Number(t)
}

/**
 * "쇼핑몰에서 찾아보기" — 제휴 쇼핑몰 검색 화면 주소. 쇼핑몰은 상위 10개를 보여 주고, 상품 상세의 [등록]이
 * 고른 상품을 붙여 returnUrl 로 돌려보낸다 (demo-mall src/lib/pick.js). 쇼핑몰 주소를 모르면 null
 */
export function mallSearchUrl(baseUrl, keyword, returnUrl) {
  if (!baseUrl) return null
  const qs = new URLSearchParams({ sword: keyword.trim(), pick: '1', return_url: returnUrl })
  return `${baseUrl.replace(/\/+$/, '')}/search?${qs}`
}

/**
 * 쇼핑몰에서 돌아온 주소의 쿼리 → 고른 상품. 아는 쇼핑몰(malls 의 mallKey)이고 상품 번호가 있을 때만.
 * 상품 주소는 쇼핑몰이 보낸 값을 믿지 않고 그 쇼핑몰 주소로 만든다
 *   { mallKey, mallName, productRef, optionId, productName, sellerName, productUrl, pack } | null
 *   pack = { amount, unit('g' · 'mL' · '개'), kind, price } 칸마다 모르면 null (포장 규격 · 구매 단가를 미리 채울 때)
 */
export function mallPickFrom(search, malls) {
  const q = new URLSearchParams(search)
  const mall = (malls ?? []).find((m) => m.mallKey === q.get('mallKey'))
  const productRef = q.get('productRef')?.trim() ?? ''
  if (!mall?.baseUrl || !/^[\w-]{1,100}$/.test(productRef)) return null
  const clip = (v, n) => (v ?? '').trim().slice(0, n)
  return {
    mallKey: mall.mallKey,
    mallName: mall.mallName,
    productRef,
    optionId: clip(q.get('optionId'), 100) || null,
    productName: clip(q.get('productName'), 200) || productRef,
    sellerName: clip(q.get('sellerName'), 100) || null,
    productUrl: `${mall.baseUrl.replace(/\/+$/, '')}/goods/${encodeURIComponent(productRef)}`,
    pack: packFrom(q),
  }
}

const PACK_UNITS = { g: 'G', mL: 'ML', 개: 'EA' } // 쇼핑몰 용량 단위 → 관리 단위
// 쇼핑몰 포장 모양 → 구매 단위 (모르는 모양은 채우지 않는다)
const PACK_KIND_LABEL = { carton: '팩', punnet: '팩', bag: '봉', pouch: '봉', bottle: '병', jar: '병', box: '박스', tray: '박스', block: '개', tub: '개' }

function packFrom(q) {
  const num = (key) => (q.get(key)?.trim() ? Number(q.get(key)) : NaN) // 칸이 없으면 0 이 아니라 모름
  const amount = num('packAmount')
  const price = num('price')
  return {
    amount: Number.isFinite(amount) && amount > 0 && amount <= 10_000_000 ? amount : null,
    unit: PACK_UNITS[q.get('packUnit')] ? q.get('packUnit') : null,
    kind: PACK_KIND_LABEL[q.get('packKind')] ? q.get('packKind') : null,
    price: Number.isInteger(price) && price >= 0 && price <= 1_000_000_000 ? price : null,
  }
}

/**
 * 고른 쇼핑몰 상품으로 채울 포장 규격 · 구매 단가 (화면 입력 글자). 바꿀 값만 돌려준다.
 *   관리 단위를 아직 바꿀 수 있으면(새 품목) 상품 용량 단위로 맞춘다. 바꿀 수 없는데 단위가 다르면 포장 규격은 채우지 않는다 (mismatch)
 *   예) 1kg 원두 → { unit: 'G', packSize: '1000', packLabel: '봉', packPrice: '22000' }
 */
export function packFillFrom(pack, { unit, unitLocked }) {
  if (!pack) return {}
  const fill = {}
  const target = pack.unit ? PACK_UNITS[pack.unit] : null
  if (target && pack.amount) {
    if (target === unit || !unitLocked) {
      if (target !== unit) fill.unit = target
      fill.packSize = String(pack.amount)
    } else {
      fill.mismatch = true
    }
  }
  if (pack.kind) fill.packLabel = PACK_KIND_LABEL[pack.kind]
  if (pack.price != null) fill.packPrice = String(pack.price)
  return fill
}
