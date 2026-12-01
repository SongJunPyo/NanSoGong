import test from 'node:test'
import assert from 'node:assert/strict'
import { bankCostDraft, bankCostRequest, canLinkExpense, canMergeExpenses, canSelectPayrollBank, canSplitPayroll, expenseMinorUnits, minorUnitsText, payrollReplacementRequest } from './expenseReviewModel.js'

const bank = { bankTransactionId: 10, category: 'PAYROLL', date: '2026-11-25', amount: '100.25', linkedExpenseId: null }
const expense = { expenseId: 7, category: 'PAYROLL', amount: '100.25', status: 'APPLIED', source: 'MANUAL', bankTransactionId: null }

test('출금 비용은 출금일 하루를 기본으로 사용하고 원본 금액·거래 내용을 전송하지 않는다', () => {
  const input = bankCostRequest(bank, bankCostDraft(bank))
  assert.deepEqual(input, { category: 'PAYROLL', periodStart: '2026-11-25', periodEnd: '2026-11-25', allocation: 'ON_DATE', memo: null })
  assert.equal(input.amount, undefined); assert.equal(input.description, undefined)
  const month = bankCostRequest(bank, { ...bankCostDraft(bank), periodStart: '2026-11-01', periodEnd: '2026-11-30', allocation: 'EVEN', memo: '  급여  ' })
  assert.equal(month.memo, '급여'); assert.equal(month.allocation, 'EVEN')
  assert.throws(() => bankCostRequest(bank, { ...bankCostDraft(bank), periodEnd: '2026-11-24' }), /종료일/)
})

test('재료 구매 대금·미분류·이미 연결된 출금의 새 비용 등록을 막는다', () => {
  for (const category of ['SUPPLIER_PAYMENT', 'NEEDS_CHECK', 'SETTLEMENT']) assert.throws(() => bankCostRequest({ ...bank, category }, { ...bankCostDraft(bank), category }), /분류/)
  assert.throws(() => bankCostRequest({ ...bank, linkedExpenseId: 8 }, bankCostDraft(bank)), /이미 비용/)
  assert.throws(() => bankCostRequest(bank, { ...bankCostDraft(bank), category: 'RENT' }), /먼저 저장/)
})

test('동일 금액·분류의 반영 중 미연결 비용만 연결하고 서로 다른 출금은 합치지 않는다', () => {
  assert.equal(Boolean(canLinkExpense(bank, expense)), true)
  for (const changes of [{ category: 'RENT' }, { amount: '100.24' }, { status: 'EXCLUDED' }, { status: 'DUPLICATE_CANDIDATE' }, { bankTransactionId: 11 }, { duplicateOfExpenseId: 9 }]) assert.equal(Boolean(canLinkExpense(bank, { ...expense, ...changes })), false)
  const candidate = { ...expense, expenseId: 8, status: 'DUPLICATE_CANDIDATE', bankTransactionId: 10 }
  assert.equal(canMergeExpenses(candidate, expense), true)
  assert.equal(canMergeExpenses(candidate, { ...expense, bankTransactionId: 11 }), false)
  assert.equal(canMergeExpenses(candidate, { ...expense, bankTransactionId: 10 }), true)
})

test('소수 합계와 큰 문자열 금액은 정수로 비교하고 정밀도를 잃은 JSON 숫자는 거절한다', () => {
  assert.equal(expenseMinorUnits('0.1') + expenseMinorUnits('0.2'), 30n)
  assert.equal(minorUnitsText(expenseMinorUnits('99999999999999999.99')), '99999999999999999.99')
  for (const value of [null, -1, '1.001', '1e10', Number.NaN, 2 ** 46, '100000000000000000']) assert.equal(expenseMinorUnits(value), null)
  assert.equal(expenseMinorUnits('0'), 0n)
  assert.throws(() => bankCostRequest({ ...bank, amount: 2 ** 46 }, bankCostDraft(bank)), /원본 금액/)
})

test('급여 분리는 2~100개의 서로 다른 미연결 인건비 출금과 원본 합계 일치가 필요하다', () => {
  const original = { ...expense, amount: '0.3' }
  const parts = [{ ...bank, amount: '0.1', memo: '  직원 A ' }, { ...bank, bankTransactionId: 11, amount: '0.2' }]
  assert.deepEqual(payrollReplacementRequest(original, parts), [{ bankTransactionId: 10, memo: '직원 A' }, { bankTransactionId: 11, memo: null }])
  assert.throws(() => payrollReplacementRequest(expense, parts), /합계/)
  assert.throws(() => payrollReplacementRequest(original, [parts[0]]), /2~100/)
  assert.throws(() => payrollReplacementRequest(original, [parts[0], parts[0]]), /서로 다른/)
  assert.throws(() => payrollReplacementRequest(original, Array.from({ length: 101 }, (_, i) => ({ ...bank, bankTransactionId: i }))), /2~100/)
  for (const changes of [{ linkedExpenseId: 1 }, { category: 'SUPPLIER_PAYMENT' }, { category: 'NEEDS_CHECK' }, { amount: 2 ** 46 }]) assert.equal(canSelectPayrollBank({ ...bank, ...changes }), false)
  for (const changes of [{ source: 'BANK' }, { status: 'EXCLUDED' }, { category: 'RENT' }, { bankTransactionId: 10 }]) assert.equal(canSplitPayroll({ ...expense, ...changes }), false)
})
