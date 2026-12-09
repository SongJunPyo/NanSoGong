import assert from 'node:assert/strict'
import test from 'node:test'
import { improveDirectionSummary } from './menuModel.js'
import {
  aiFailureMessage, categoryGroupText, improveEmptyMessage, raisedLines, costGroupLabel, profitChangeLine, targetRateText, draftUnitNote, groupCostRatesError, groupCostRatesForm, rateText, toGroupCostRates, fetchedAtText, groupByTemperature, newMenuFailureMessage, rowsFromSuggestion, suggestedCostRateNote, targetCostRateError, seasonOf, suggestionDraft, trendSourceLink, trendSummary, inSeason, isNewMenu, menuState, previewOptions, recentRange, recipeRowsFromSuggestion,
  costNotice, sameRecipe, takeoutCostText, toMenuRequest, validateMenuDraft, validateRecipeRows, emptyMenuDraft, draftFromMenu,
  pickedTrendKeyword, shownTrendKeywords, trendKeywordsView, itemUnitFromRow, linkedUnitNote,
} from './menuModel.js'

test('트렌드 키워드: 공백 · 빈 단어 · 같은 단어를 빼고 최대 4개, 키워드 · 이유만 옮긴다', () => {
  const view = trendKeywordsView({
    baseDate: '2026-12-04',
    keywords: [
      { keyword: ' 두바이 쫀득쿠키 ', reason: '피스타치오 디저트가 화제', sources: [{ title: '기사', url: 'https://news.example.com/a', date: '2026-12-01' }] },
      { keyword: '   ', reason: '빈 단어', sources: [] },
      { keyword: '두바이 쫀득쿠키', reason: '같은 단어', sources: [] },
      { keyword: '말차', sources: null },
      { keyword: '흑임자' }, { keyword: '밤' }, { keyword: '다섯째' },
    ],
  })
  assert.equal(view.baseText, '12월 4일 기준')
  assert.deepEqual(view.keywords.map((entry) => entry.keyword), ['두바이 쫀득쿠키', '말차', '흑임자', '밤'])
  assert.deepEqual(view.keywords[0], { keyword: '두바이 쫀득쿠키', reason: '피스타치오 디저트가 화제' })
  assert.deepEqual(view.keywords[1], { keyword: '말차', reason: '' })
})

test('트렌드 키워드: 보여 줄 키워드가 없으면 null, 기준일이 날짜가 아니면 기준일 문구를 비운다', () => {
  assert.equal(trendKeywordsView({ baseDate: null, keywords: [] }), null)
  assert.equal(trendKeywordsView({ baseDate: '2026-12-04', keywords: [{ keyword: ' ' }] }), null)
  assert.equal(trendKeywordsView(undefined), null)
  assert.equal(trendKeywordsView({ baseDate: '2026-01-09', keywords: [{ keyword: '말차' }] }).baseText, '1월 9일 기준')
  assert.equal(trendKeywordsView({ baseDate: '2026-12-04T00:00:00Z', keywords: [{ keyword: '말차' }] }).baseText, '')
})

test('추천에 보낼 키워드: 지금 목록에 있는 키워드만, 아니면 선택 안 함(null)', () => {
  const view = { baseText: '', keywords: [{ keyword: '말차' }, { keyword: '흑임자' }] }
  assert.equal(pickedTrendKeyword(view, '말차'), '말차')
  assert.equal(pickedTrendKeyword(view, null), null)
  assert.equal(pickedTrendKeyword(view, '딸기'), null)   // 목록이 바뀌어 빠진 키워드
  assert.equal(pickedTrendKeyword(null, '말차'), null)   // 조회 실패 · 키워드 없음
})

test('트렌드 키워드: 다시 조회하다 실패하면 전에 받은 목록을 쓰지 않는다', () => {
  const view = { baseText: '', keywords: [{ keyword: '말차', reason: '' }] }
  assert.equal(shownTrendKeywords({ data: view, isError: false }), view)
  assert.equal(shownTrendKeywords({ data: view, isError: true }), null)   // 이전 성공 data 가 남아 있어도 숨긴다
  assert.equal(shownTrendKeywords({ data: undefined, isError: false }), null)   // 조회 중
  assert.equal(pickedTrendKeyword(shownTrendKeywords({ data: view, isError: true }), '말차'), null)
})

const categories = [
  { id: 1, name: '커피', group: 'DRINK', seasonal: false },
  { id: 2, name: '시즌', group: 'DRINK', seasonal: true },
  { id: null, name: '포스분류', group: null, seasonal: false },
]
const menu = (changes = {}) => ({ id: 1, name: '아메리카노', category: '커피', price: 4500, saleStatus: 'ON_SALE', source: 'MANUAL', temperatures: [], seasonStartMonth: null, seasonEndMonth: null, deletedAt: null, ...changes })

test('메뉴 상태는 삭제 → 판매 중지 → 품절 → 시즌 외 → 판매 중 순으로 본다', () => {
  assert.equal(menuState(menu({ deletedAt: '2026-11-30T00:00:00Z', saleStatus: 'INACTIVE' }), 11).code, 'DELETED')
  assert.equal(menuState(menu({ saleStatus: 'INACTIVE' }), 11).code, 'PAUSED')
  assert.equal(menuState(menu({ saleStatus: 'SOLD_OUT', seasonStartMonth: 6, seasonEndMonth: 8 }), 11).code, 'SOLD_OUT')
  assert.equal(menuState(menu({ seasonStartMonth: 6, seasonEndMonth: 8 }), 11).code, 'OFF_SEASON')
  assert.equal(menuState(menu(), 11).code, 'SELLING')
})

test('시즌은 해를 넘기는 기간(12월~4월)도 판단한다', () => {
  const winter = menu({ seasonStartMonth: 12, seasonEndMonth: 4 })
  assert.equal(inSeason(winter, 1), true)
  assert.equal(inSeason(winter, 12), true)
  assert.equal(inSeason(winter, 5), false)
  assert.equal(inSeason(menu(), 7), true)
})

test('NEW 표시는 앱에서 등록한 지 7일 안의 메뉴만', () => {
  const now = new Date('2026-11-30T00:00:00Z')
  assert.equal(isNewMenu(menu({ createdAt: '2026-11-25T00:00:00Z' }), now), true)
  assert.equal(isNewMenu(menu({ createdAt: '2026-11-20T00:00:00Z' }), now), false)
  assert.equal(isNewMenu(menu({ createdAt: '2026-11-29T00:00:00Z', source: 'POS' }), now), false)
})

test('HOT · ICE 한 개씩인 같은 이름 메뉴만 묶고 원래 순서를 지킨다', () => {
  const rows = groupByTemperature([
    menu({ id: 1, name: '아이스 아메리카노', temperatures: ['ICE'] }),
    menu({ id: 2, name: '라떼', temperatures: ['HOT', 'ICE'] }),
    menu({ id: 3, name: '아메리카노 (HOT)', temperatures: ['HOT'] }),
    menu({ id: 4, name: '아메리카노', category: '디저트', temperatures: ['HOT'] }),
  ])
  assert.deepEqual(rows.map((row) => row.members.map((entry) => entry.id)), [[3, 1], [2], [4]])
  assert.equal(rows[0].name, '아메리카노')
})

test('메뉴 입력 검증과 요청 본문: 시즌 기간은 시즌 카테고리에서만 보낸다', () => {
  const draft = { name: ' 딸기라떼 ', category: '시즌', price: 6000, spec: null, seasonStartMonth: 12, seasonEndMonth: 4, sizes: ['LARGE', 'SMALL'], temperatures: ['ICE', 'HOT'] }
  assert.equal(validateMenuDraft(draft, categories), '')
  assert.deepEqual(toMenuRequest(draft, categories), { name: '딸기라떼', category: '시즌', price: 6000, spec: null, seasonStartMonth: 12, seasonEndMonth: 4, sizes: ['SMALL', 'LARGE'], temperatures: ['HOT', 'ICE'], expectedDailySales: null })
  assert.equal(toMenuRequest({ ...draft, category: '커피' }, categories).seasonStartMonth, null)
  assert.match(validateMenuDraft({ ...draft, name: '  ' }, categories), /메뉴명/)
  assert.match(validateMenuDraft({ ...draft, price: 0 }, categories), /판매가/)
  assert.match(validateMenuDraft({ ...draft, price: 4500.5 }, categories), /판매가/)
  assert.match(validateMenuDraft({ ...draft, category: '' }, categories), /카테고리/)
  assert.match(validateMenuDraft({ ...draft, seasonEndMonth: 13 }, categories), /시즌/)
  assert.match(validateMenuDraft({ ...draft, sizes: ['VENTI'] }, categories), /사이즈/)
})

test('하루 예상 판매량: 선택 칸, 1 ~ 100000 정수만, 비우면 null 로 보낸다', () => {
  const draft = { ...emptyMenuDraft('커피'), name: '밤라떼', price: 5500 }
  assert.equal(draft.expectedDailySales, '')
  assert.equal(toMenuRequest(draft, categories).expectedDailySales, null)
  assert.equal(toMenuRequest({ ...draft, expectedDailySales: '15' }, categories).expectedDailySales, 15)
  assert.equal(validateMenuDraft({ ...draft, expectedDailySales: '15' }, categories), '')
  assert.match(validateMenuDraft({ ...draft, expectedDailySales: '0' }, categories), /하루 예상 판매량/)
  assert.match(validateMenuDraft({ ...draft, expectedDailySales: '2.5' }, categories), /하루 예상 판매량/)
  assert.match(validateMenuDraft({ ...draft, expectedDailySales: '100001' }, categories), /하루 예상 판매량/)
  assert.equal(draftFromMenu({ id: 1, name: '밤라떼', price: 5500, expectedDailySales: 20 }).expectedDailySales, '20')
  assert.equal(draftFromMenu({ id: 1, name: '밤라떼', price: 5500 }).expectedDailySales, '')
})

test('레시피 검증: 등록 품목만 · 같은 품목 한 줄 · 기본은 양수와 모든 주문 줄 · 옵션은 0 이 아닌 증감량', () => {
  const row = (changes = {}) => ({ itemId: 1, name: '원두', unit: 'G', quantity: 18, appliesTo: 'ALL', ...changes })
  assert.equal(validateRecipeRows([row(), row({ itemId: 2, appliesTo: 'TAKEOUT_DELIVERY' })]), '')
  assert.match(validateRecipeRows([row({ itemId: null })]), /재고 품목/)
  assert.match(validateRecipeRows([row(), row({ appliesTo: 'DINE_IN' })]), /두 번/)
  assert.match(validateRecipeRows([row({ quantity: 0 })]), /0보다 큰/)
  assert.match(validateRecipeRows([row({ quantity: 0.0001 })]), /셋째 자리/)
  assert.match(validateRecipeRows([row({ appliesTo: 'DINE_IN' })]), /모든 주문/)
  assert.equal(validateRecipeRows([row({ quantity: -18, appliesTo: 'DINE_IN' })], { delta: true }), '')
  assert.match(validateRecipeRows([row({ quantity: 0 })], { delta: true }), /0이 아닌/)
  assert.equal(sameRecipe([row(), row({ itemId: 2 })], [row({ itemId: 2, quantity: '18' }), row()]), true)
  assert.equal(sameRecipe([row()], [row({ quantity: 20 })]), false)
})

test('AI 초안은 서버 검증 결과의 품목 · 관리 단위 사용량을 쓰고 새 재료는 품목을 비운다', () => {
  const rows = recipeRowsFromSuggestion({
    payload: { lines: [{ itemName: '우유', quantity: '0.2', unit: 'L' }, { itemName: '오트밀크', quantity: '200', unit: 'ml' }] },
    evidence: { lines: [{ ok: true, itemId: 7, normalizedQty: 200, unit: 'ML' }, { ok: true, reason: 'NEW_ITEM', itemId: null, unit: 'ML' }] },
  })
  assert.deepEqual(rows[0], { itemId: 7, name: '우유', unit: 'ML', quantity: 200, appliesTo: 'ALL', note: '' })
  assert.equal(rows[1].itemId, null)
  assert.match(rows[1].note, /새 재료/)
})

test('새 재료도 서버가 관리 단위로 바꾼 사용량을 쓴다 (0.2 L → 200 ML, 품목을 나중에 골라도 0.2 ML 가 되지 않음)', () => {
  const [row] = recipeRowsFromSuggestion({
    payload: { lines: [{ itemName: '오트밀크', quantity: '0.2', unit: 'L' }] },
    evidence: { lines: [{ ok: true, reason: 'NEW_ITEM', itemId: null, normalizedQty: 200, unit: 'ML' }] },
  })
  assert.equal(row.itemId, null)
  assert.equal(row.quantity, 200)
  assert.equal(row.unit, 'ML')
})

test('옵션 미리보기는 모든 주문 줄을 품목별로 더하고 음수면 알린다', () => {
  const base = [{ itemId: 1, name: '우유', unit: 'ML', quantity: 200, appliesTo: 'ALL' }, { itemId: 9, name: '컵홀더', unit: 'EA', quantity: 1, appliesTo: 'TAKEOUT_DELIVERY' }]
  const oat = { price: 500, rows: [{ itemId: 1, quantity: -200, appliesTo: 'ALL' }, { itemId: 2, name: '오트밀크', unit: 'ML', quantity: 200, appliesTo: 'ALL' }] }
  const preview = previewOptions({ price: 5000 }, base, [oat])
  assert.equal(preview.price, 5500)
  assert.deepEqual(preview.rows.map((row) => [row.itemId, row.quantity]), [[2, 200]])
  assert.equal(preview.error, '')
  assert.match(previewOptions({ price: 5000 }, base, [oat, oat]).error, /차감량/)
})

test('분석 기본 기간은 한국 날짜 기준 어제까지', () => {
  assert.deepEqual(recentRange(7, new Date('2026-11-30T16:00:00Z')), { from: '2026-11-24', to: '2026-11-30' })   // 한국 12-01 01시
  assert.deepEqual(recentRange(7, new Date('2026-11-30T03:00:00Z')), { from: '2026-11-23', to: '2026-11-29' })
})

test('AI 실패 코드와 초안 줄 이유는 사장님이 할 일로 안내한다 (코드를 그대로 보여 주지 않음)', () => {
  assert.match(aiFailureMessage('INSUFFICIENT_DATA'), /품목을 먼저 등록/)
  assert.match(aiFailureMessage('TIMED_OUT'), /다시 시도/)
  assert.doesNotMatch(aiFailureMessage('SOMETHING_NEW'), /SOMETHING_NEW/)
  const [row] = recipeRowsFromSuggestion({
    payload: { lines: [{ itemName: '우유', quantity: '20', unit: 'G' }] },
    evidence: { lines: [{ ok: false, reason: 'UNIT_MISMATCH', itemId: null, normalizedQty: null, unit: null }] },
  })
  assert.match(row.note, /관리 단위와 맞지 않는/)
  assert.equal(row.unit, 'G')
  assert.equal(row.quantity, 20)
})

test('신메뉴 추천 → 메뉴 추가 폼: 매장 재료만 품목이 채워지고 판매가는 서버 추천 판매가', () => {
  const detail = {
    menuName: '뱅쇼', category: '음료', suggestedPrice: 6500,
    lines: [
      { itemId: 7, itemName: '포도주스', quantity: 200, unit: 'ML', ok: true, reason: null },
      { itemId: null, itemName: '시나몬', quantity: 2, unit: 'G', ok: true, reason: 'NEW_ITEM' },
    ],
  }
  const rows = rowsFromSuggestion(detail)
  assert.deepEqual(rows.map((row) => [row.itemId, row.quantity, row.unit]), [[7, 200, 'ML'], [null, 2, 'G']])
  assert.equal(rows[0].note, '')
  assert.match(rows[1].note, /새 재료/)
  const draft = suggestionDraft(detail, [{ name: '음료', group: 'DRINK', seasonal: false }])
  assert.equal(draft.name, '뱅쇼')
  assert.equal(draft.category, '음료')
  assert.equal(draft.price, 6500)
  assert.equal(suggestionDraft({ ...detail, suggestedPrice: null }, []).price, '')     // 원가를 모르면 비워 둔다 (0원 아님)
})

test('트렌드 근거는 키워드마다 12주 전 · 최근 · 최고 상대 관심도로 요약하고 조회 못 함을 구분한다', () => {
  assert.equal(trendSummary(null), null)
  assert.deepEqual(trendSummary({ available: false, reason: 'NOT_CONFIGURED' }), { available: false, reason: 'NOT_CONFIGURED', rows: [] })
  const summary = trendSummary({ available: true, mock: true, startDate: '2026-09-07', endDate: '2026-11-29',
    results: [{ keyword: '뱅쇼', data: [{ period: '2026-09-07', ratio: 12.5 }, { period: '2026-10-05', ratio: 100 }, { period: '2026-11-23', ratio: 64 }] }] })
  assert.deepEqual(summary.rows, [{ keyword: '뱅쇼', first: 12.5, latest: 64, peak: 100, weeks: 3 }])
  assert.equal(summary.totalWeeks, 12)
  assert.equal(summary.mock, true)
  assert.equal(seasonOf('2026-12-01'), '겨울')
  assert.equal(seasonOf('2026-04-10'), '봄')
  assert.equal(seasonOf(null), null)
})

test('트렌드 요약은 첫 주 · 최근 주에 자료가 없으면 다른 주 값을 쓰지 않고 null (#272)', () => {
  // 계약 예시(contracts/new-menu/suggestion.request.json)의 뱅쇼: 자료가 11-23 한 주뿐
  const summary = trendSummary({ available: true, startDate: '2026-09-07', endDate: '2026-11-29', results: [
    { keyword: '뱅쇼', data: [{ period: '2026-11-23', ratio: 41.5 }] },
    { keyword: '딸기라떼', data: [{ period: '2026-09-07', ratio: 20 }, { period: '2026-10-05', ratio: 100 }] },   // 마지막 주 자료 없음
    { keyword: '없음', data: [] },
  ] })
  assert.deepEqual(summary.rows, [
    { keyword: '뱅쇼', first: null, latest: 41.5, peak: 41.5, weeks: 1 },
    { keyword: '딸기라떼', first: 20, latest: null, peak: 100, weeks: 2 },
    { keyword: '없음', first: null, latest: null, peak: null, weeks: 0 },
  ])
  assert.equal(summary.totalWeeks, 12)
  // 기간이 주 단위로 나누어떨어지지 않아도 endDate 가 든 주를 최근 주로 본다 (09-07 ~ 11-25 → 11-23 주)
  const short = trendSummary({ available: true, startDate: '2026-09-07', endDate: '2026-11-25', results: [{ keyword: '뱅쇼', data: [{ period: '2026-11-23', ratio: 7 }] }] })
  assert.equal(short.rows[0].latest, 7)
  assert.equal(short.totalWeeks, 12)
})

test('목표 원가율: 두 자리 이내 값은 부동소수 오차 없이 통과하고, 범위 · 자릿수 밖은 막는다', () => {
  for (const ok of ['20.1', '20.15', '0.29', '0.01', '30', '100', '100.00', ' 25.5 ']) assert.equal(targetCostRateError(ok), '', ok)
  // 0.01 ~ 100 사이 두 자리 값 10,000개 모두 통과 (예전 검사식은 1,146개를 막았다)
  for (let cents = 1; cents <= 10000; cents += 1) assert.equal(targetCostRateError((cents / 100).toFixed(2)), '')
  for (const bad of ['', '0', '0.00', '-1', '100.01', '101', '20.123', '1e1', 'abc', '1000', null]) assert.notEqual(targetCostRateError(bad), '', String(bad))
})

test('신메뉴 추천 실패 문구는 레시피 초안 문구와 따로 쓴다', () => {
  assert.match(newMenuFailureMessage('INSUFFICIENT_DATA'), /신메뉴/)
  assert.match(newMenuFailureMessage('GENERATION_FAILED'), /다시 추천받아/)
  assert.doesNotMatch(newMenuFailureMessage('GENERATION_FAILED'), /재료를 직접 입력/)
  assert.match(newMenuFailureMessage('UNKNOWN'), /신메뉴를 추천하지 못했어요/)
})

test('쓸 수 없는 요청사항은 다시 시도가 아니라 글을 고쳐 적게 안내한다', () => {
  assert.match(newMenuFailureMessage('FOCUS_OFF_TOPIC'), /요청사항/)
  assert.match(newMenuFailureMessage('FOCUS_UNKNOWN_ITEM'), /요청사항/)
  assert.match(newMenuFailureMessage('FOCUS_UNKNOWN_ITEM'), /재고 품목으로 먼저 등록/)
  for (const code of ['FOCUS_OFF_TOPIC', 'FOCUS_UNKNOWN_ITEM']) assert.doesNotMatch(newMenuFailureMessage(code), /잠시 후/)
})

test('새 재료 줄은 AI 초안 수량 · 단위를 기억하고, 단위가 다른 품목을 고르면 안내를 남긴다', () => {
  const [found, fresh] = rowsFromSuggestion({ lines: [
    { itemId: 3, itemName: '우유', quantity: 200, unit: 'ML', ok: true, reason: null },
    { itemId: null, itemName: '연유', quantity: 1, unit: 'L', ok: true, reason: 'NEW_ITEM' },
  ] })
  assert.equal(found.draftUnit, undefined)
  assert.deepEqual([fresh.draftQuantity, fresh.draftUnit], [1, 'L'])
  assert.match(draftUnitNote(fresh, { unit: 'ML' }), /AI 초안은 1.*ml/i)
  assert.equal(draftUnitNote(fresh, { unit: 'L' }), '')
  assert.equal(draftUnitNote(found, { unit: 'G' }), '')
})

test('트렌드 요약은 조회 시각을 함께 준다', () => {
  assert.equal(trendSummary({ available: true, fetchedAt: '2026-11-30T01:00:00Z', results: [] }).fetchedAt, '2026-11-30T01:00:00Z')
  assert.equal(trendSummary({ available: true, results: [] }).fetchedAt, null)
})

test('트렌드 조회 시각은 한국 시간으로, 원가율 반올림 안내는 목표와 다를 때만', () => {
  assert.equal(fetchedAtText('2026-11-30T01:00:00Z'), '11월 30일 10:00 조회')
  assert.equal(fetchedAtText('2026-11-30T15:05:00Z'), '12월 1일 00:05 조회')
  assert.equal(fetchedAtText(null), '')
  assert.equal(suggestedCostRateNote({ suggestedCostRate: 30, targetCostRate: 30 }), '')
  assert.equal(suggestedCostRateNote({ suggestedCostRate: '30.0', targetCostRate: '30.00' }), '')
  assert.match(suggestedCostRateNote({ suggestedCostRate: 29.6, targetCostRate: 30 }), /반올림/)
  assert.equal(suggestedCostRateNote({ suggestedCostRate: null, targetCostRate: 30 }), '')
})

test('그룹 원가율: 빈칸은 기본 원가율(null), 값은 목표 원가율과 같은 기준으로 검사한다', () => {
  assert.deepEqual(groupCostRatesForm({ targetCostRate: 30, drinkCostRate: 25.5, milkDrinkCostRate: null, dessertCostRate: 35 }),
    { drinkCostRate: '25.5', milkDrinkCostRate: '', dessertCostRate: '35' })
  assert.deepEqual(groupCostRatesForm(undefined), { drinkCostRate: '', milkDrinkCostRate: '', dessertCostRate: '' })
  assert.equal(groupCostRatesError({ drinkCostRate: '', milkDrinkCostRate: ' 28 ', dessertCostRate: '20.12' }), '')
  assert.match(groupCostRatesError({ drinkCostRate: '0' }), /^우유 없는 음료: /)
  assert.match(groupCostRatesError({ dessertCostRate: '100.001' }), /^디저트: /)
  assert.deepEqual(toGroupCostRates({ drinkCostRate: '', milkDrinkCostRate: ' 28 ', dessertCostRate: '20.12' }),
    { drinkCostRate: null, milkDrinkCostRate: 28, dessertCostRate: 20.12 })
})

test('메뉴 개선 추천 표시: 그룹 · 원가율', () => {
  assert.equal(costGroupLabel('MILK_DRINK'), '우유 든 음료')
  assert.equal(costGroupLabel(null), '그룹 없음')
  assert.equal(rateText(34.25), '34.3%')
  assert.equal(rateText(null), '—')                                     // 모르면 0% 가 아니다
})

test('메뉴 개선 후보 한 줄: 목표 원가율은 저장 값 그대로, 같은 이름은 한 번, 변화 없음은 같아요', () => {
  assert.equal(targetRateText(20.12), '20.12%')                         // 20.1% 로 반올림하지 않는다
  assert.equal(targetRateText(30), '30%')
  assert.equal(categoryGroupText('디저트', 'DESSERT'), '디저트')
  assert.equal(categoryGroupText('커피', 'MILK_DRINK'), '커피 · 우유 든 음료')
  assert.equal(categoryGroupText(null, null), '카테고리 없음 · 그룹 없음')
  const won = (value) => value + '원'
  assert.equal(profitChangeLine({ previousGrossProfit: 3500, grossProfit: 3500, profitChangeRate: 0 }, won), '3500원 · 28일 전과 같아요')
  assert.equal(profitChangeLine({ previousGrossProfit: 2950, grossProfit: 2630, profitChangeRate: -10.8 }, won), '2950원 → 2630원 (-10.8%)')
  assert.equal(profitChangeLine({ previousGrossProfit: null, grossProfit: 2630, profitChangeRate: null }, won), '28일 전과 비교할 수 없어요')
})

test('원가가 오른 재료는 단가가 오른 것만 (내림 · 그대로 · 모름은 빼기)', () => {
  const lines = [
    { itemName: '우유', unitCost: 4, previousUnitCost: 2.5 },
    { itemName: '시럽', unitCost: 8, previousUnitCost: 10 },        // 내림
    { itemName: '컵', unitCost: 100, previousUnitCost: 100 },      // 그대로
    { itemName: '얼음', unitCost: 1, previousUnitCost: null },     // 그때 단가 모름
  ]
  assert.deepEqual(raisedLines(lines).map((line) => line.itemName), ['우유'])
  assert.deepEqual(raisedLines(undefined), [])
})

test('개선 후보가 없을 때: 계산하지 못한 메뉴가 있으면 모두 목표 안이라고 하지 않는다', () => {
  assert.equal(improveEmptyMessage(0).title, '개선이 필요한 메뉴가 없어요')
  assert.match(improveEmptyMessage(2).title, /판단할 수 있는 메뉴 중에는/)
  assert.match(improveEmptyMessage(2).body, /2개는 판단하지 못했어요/)
  assert.doesNotMatch(improveEmptyMessage(2).body, /목표 안에 있어요/)
})

test('트렌드 출처 링크는 실제로 조회한 네이버 데이터랩 값일 때만 (#203)', () => {
  const real = { available: true, mock: false, source: 'NAVER_DATALAB', results: [] }
  assert.deepEqual(trendSourceLink(real), { url: 'https://datalab.naver.com/keyword/trendSearch.naver', label: '네이버 데이터랩에서 보기' })
  assert.equal(trendSourceLink({ ...real, mock: true }), null)                          // 예시(목업) 데이터
  assert.equal(trendSourceLink({ available: false, reason: 'UNAVAILABLE', source: 'NAVER_DATALAB' }), null)
  assert.equal(trendSourceLink({ ...real, source: 'OTHER' }), null)
  assert.equal(trendSourceLink(null), null)                                             // 조회하지 않음
})

test('옵션 초안은 수량 안내를 "0이 아닌 값"으로, 기본 메뉴 초안은 "0보다 큰 값"으로 한다 (#220)', () => {
  const suggestion = { payload: { lines: [{ itemName: '우유', quantity: '0', unit: 'ML' }] }, evidence: { lines: [{ ok: false, reason: 'INVALID_QTY', itemId: 2, unit: 'ML' }] } }
  assert.match(recipeRowsFromSuggestion(suggestion, { delta: true })[0].note, /0이 아닌 값/)
  assert.match(recipeRowsFromSuggestion(suggestion)[0].note, /0보다 큰 값/)
  assert.match(aiFailureMessage('BASE_MENU_NOT_FOUND'), /기본 메뉴를 먼저 확인/)
})

test('포장 · 배달 원가는 매장과 다를 때만 한 줄로 보여 준다 (#357)', () => {
  const line = (itemId, itemName) => ({ itemId, itemName })
  const base = { status: 'COMPLETE', cost: '772.00', missingCostItemIds: [], lines: [line(1, '원두'), line(2, '컵')] }
  assert.equal(takeoutCostText({ ...base, takeout: null }), '')
  assert.equal(takeoutCostText({ ...base, takeout: { status: 'COMPLETE', cost: '772.00', costRate: '17.2', grossProfit: '3728.00', lines: [], missingCostItemIds: [] } }), '')
  assert.equal(takeoutCostText({ ...base, takeout: { status: 'COMPLETE', cost: '852.00', costRate: '18.9', grossProfit: '3648.00', lines: [], missingCostItemIds: [] } }),
    '포장 · 배달 원가 852원 · 원가율 18.9% · 1개당 이익 3,648원')
  const lid = { status: 'MISSING_COST', cost: null, lines: [line(1, '원두'), line(3, '뚜껑')], missingCostItemIds: [3] }
  assert.equal(takeoutCostText({ ...base, takeout: lid }), '포장 · 배달 원가: 단가가 없는 품목 뚜껑')
  // 매장 기준에서 이미 알려 준 품목은 다시 알리지 않는다
  assert.equal(takeoutCostText({ ...base, status: 'MISSING_COST', missingCostItemIds: [3], takeout: lid }), '')
  // 매장 원가를 못 구해도 포장 원가가 계산됐으면 보여 준다 (매장 전용 재료 단가 없음 · 포장 전용 줄만 있는 옵션)
  const done = { status: 'COMPLETE', cost: '772.00', costRate: '17.2', grossProfit: '3728.00', lines: [], missingCostItemIds: [] }
  assert.equal(takeoutCostText({ ...base, status: 'MISSING_COST', cost: null, missingCostItemIds: [4], takeout: done }),
    '포장 · 배달 원가 772원 · 원가율 17.2% · 1개당 이익 3,728원')
  assert.equal(takeoutCostText({ ...base, status: 'NO_RECIPE', cost: null, takeout: { ...done, cost: '30.00', costRate: '10.0', grossProfit: '270.00' } }),
    '포장 · 배달 원가 30원 · 원가율 10.0% · 1개당 이익 270원')
  assert.equal(takeoutCostText({ ...base, takeout: { ...done, cost: '5200.00', costRate: '115.6', grossProfit: '-700.00' } }),
    '포장 · 배달 원가 5,200원 · 원가율 115.6% · 1개당 이익 −700원')
})

test('포장 · 배달 전용 줄만 있는 옵션은 레시피 등록을 안내하지 않는다', () => {
  const line = (itemId, itemName) => ({ itemId, itemName })
  const none = { status: 'NO_RECIPE', cost: null, lines: [], missingCostItemIds: [] }
  assert.deepEqual(costNotice({ ...none, takeout: null }), { title: '원가 레시피 등록 필요', text: '레시피를 등록하면 원가를 계산해요.' })
  assert.deepEqual(costNotice({ ...none, takeout: { ...none } }), { title: '원가 레시피 등록 필요', text: '레시피를 등록하면 원가를 계산해요.' })
  const sleeve = { status: 'COMPLETE', cost: '30.00', lines: [line(5, '슬리브')], missingCostItemIds: [] }
  assert.deepEqual(costNotice({ ...none, takeout: sleeve }), { title: '포장 · 배달 전용 레시피', text: '매장 주문에는 쓰는 재료가 없어요.' })
  assert.deepEqual(costNotice({ ...none, takeout: { ...sleeve, status: 'MISSING_COST', missingCostItemIds: [5] } }).title, '포장 · 배달 전용 레시피')
  const missing = { status: 'MISSING_COST', cost: null, lines: [line(1, '원두'), line(2, '컵')], missingCostItemIds: [2], takeout: sleeve }
  assert.deepEqual(costNotice(missing), { title: '원가 단가 보완 필요', text: '단가가 없는 품목: 컵 · 재고 품목에서 단가를 입력해 주세요.' })
})


test('개선 제안 요약은 앞의 사실 설명 대신 실제 제안 문장을 보존하고 긴 내용만 줄인다', () => {
  const text = '현재 원가율은 29.8%입니다. 단가는 비교 시점과 같습니다. 이익은 3,160원입니다. 제안으로, 참고 판매가를 확인해 보세요. 거래처의 구매 단위를 점검하면 원가를 낮출 여지가 있습니다.'
  assert.equal(improveDirectionSummary(text), '제안으로, 참고 판매가를 확인해 보세요. 거래처의 구매 단위를 점검하면 원가를 낮출 여지가 있습니다.')
  assert.equal(improveDirectionSummary('받은 문장 하나입니다.'), '받은 문장 하나입니다.')
  assert.equal(improveDirectionSummary(''), '')
  assert.ok([...improveDirectionSummary('검토해 보세요 ' + '가'.repeat(400))].length <= 221)
})

test('재료 줄 단위 → 새 품목 관리 단위: 대소문자 · kg · L 를 맞추고, 모르는 단위는 비운다', () => {
  assert.equal(itemUnitFromRow('G'), 'G')
  assert.equal(itemUnitFromRow('ml'), 'ML')
  assert.equal(itemUnitFromRow('mL'), 'ML')
  assert.equal(itemUnitFromRow('kg'), 'G')
  assert.equal(itemUnitFromRow('L'), 'ML')
  assert.equal(itemUnitFromRow('EA'), 'EA')
  assert.equal(itemUnitFromRow(' 개 '), 'EA')
  assert.equal(itemUnitFromRow('큰술'), '')
  assert.equal(itemUnitFromRow(null), '')
})

test('팝업으로 연결한 품목: 줄 단위와 관리 단위가 다를 때만 사용량을 다시 보라고 알린다', () => {
  assert.equal(linkedUnitNote({ unit: 'G', quantity: 15 }, { unit: 'G' }), '')
  assert.equal(linkedUnitNote({ unit: null, quantity: '' }, { unit: 'EA' }), '')
  assert.match(linkedUnitNote({ unit: 'G', quantity: 15 }, { unit: 'EA' }), /레시피 단위\(g\)와 품목 관리 단위\(개\)/)
  assert.match(linkedUnitNote({ unit: 'kg', quantity: 0.2 }, { unit: 'G' }), /kg.*g 기준/)
  // AI 초안 단위 안내가 있으면 그 안내를 쓴다
  assert.match(linkedUnitNote({ unit: 'EA', draftUnit: 'ML', draftQuantity: 200 }, { unit: 'EA' }), /AI 초안은 200ml/)
})
