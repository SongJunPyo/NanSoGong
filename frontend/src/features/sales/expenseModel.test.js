import assert from 'node:assert/strict'
import test from 'node:test'
import { expenseDraft, expenseDraftError, expenseManageUrl, expenseSaveMessage, formatExpenseAmount, toExpenseRequest } from './expenseModel.js'

const draft = { category: 'RENT', amount: '1500000', periodStart: '2026-11-01', periodEnd: '2026-11-30', allocation: 'EVEN', memo: '  임대료  ' }

test('비용 원본: 0원 · 소수 · 최대 DECIMAL(19,2)을 부동소수 변환 없이 전송한다', () => {
  for (const [value, expected] of [['0', '0'], ['1,500,000.25', '1500000.25'], ['000.10', '0.10'], ['99999999999999999.99', '99999999999999999.99']]) {
    assert.equal(expenseDraftError({ ...draft, amount: value }), '')
    assert.equal(toExpenseRequest({ ...draft, amount: value }).amount, expected)
  }
  assert.deepEqual(toExpenseRequest(draft), { ...draft, memo: '임대료' })
  for (const amount of ['', '-1', 'NaN', '1e3', '0.001', '100000000000000000']) assert.notEqual(expenseDraftError({ ...draft, amount }), '')
})

test('비용 적용 기간은 366일보다 길어도 되며, 실제 날짜 · 순서 · 하루 반영을 검증한다', () => {
  assert.equal(expenseDraftError({ ...draft, periodEnd: '2028-12-31' }), '')
  assert.equal(expenseDraftError({ ...draft, periodStart: '2024-02-29', periodEnd: '2024-02-29' }), '')
  for (const change of [{ periodStart: '2026-02-29' }, { periodStart: '0000-01-01' }, { periodEnd: '2026-10-31' }, { allocation: 'ON_DATE' }, { category: 'SUPPLIER_PAYMENT' }, { memo: 'a'.repeat(256) }]) assert.notEqual(expenseDraftError({ ...draft, ...change }), '')
  assert.equal(expenseDraftError({ ...draft, allocation: 'ON_DATE', periodEnd: draft.periodStart }), '')
})

test('편집은 출처·연결·상태를 요청에 섞지 않고, 원본의 소수·0원과 메모를 보존한다', () => {
  const loaded = { ...draft, amount: 0.25, source: 'BANK', bankTransactionId: 9, status: 'EXCLUDED' }
  assert.deepEqual(toExpenseRequest(expenseDraft(loaded)), { ...draft, amount: '0.25', memo: '임대료' })
  assert.equal(expenseDraft({ ...loaded, amount: 0 }).amount, '0')
  assert.equal(toExpenseRequest({ ...draft, memo: '  ' }).memo, null)
})

test('중복 후보와 제외 상태를 정상 반영 성공으로 안내하지 않는다', () => {
  assert.match(expenseSaveMessage({ status: 'DUPLICATE_CANDIDATE' }), /아직.*반영되지/)
  assert.match(expenseSaveMessage({ status: 'EXCLUDED' }), /계산에서 제외/)
  assert.match(expenseSaveMessage({ status: 'APPLIED' }), /예상 이익에 반영/)
})

test('정밀도를 잃은 큰 JSON 숫자를 메모 수정만으로 원본 금액에 덮어쓰지 않는다', () => {
  const imprecise = Number('99999999999999999.99')
  const loaded = expenseDraft({ ...draft, amount: imprecise })
  assert.equal(loaded.amount, '')
  assert.throws(() => toExpenseRequest(loaded), /금액/)
  assert.equal(formatExpenseAmount(imprecise), '원본 금액 확인 필요')
  assert.equal(formatExpenseAmount(0.25), '0.25원')
  assert.equal(formatExpenseAmount(null), '확인 불가')
})

test('저장 후 해당 비용의 시작 월을 조회하며 윤년과 0001/9999년도 처리한다', () => {
  assert.match(expenseManageUrl({ periodStart: '2024-02-12' }), /to=2024-02-29/)
  assert.match(expenseManageUrl({ periodStart: '0001-01-01' }), /from=0001-01-01&to=0001-01-31/)
  assert.match(expenseManageUrl({ periodStart: '9999-12-31' }), /to=9999-12-31/)
})
