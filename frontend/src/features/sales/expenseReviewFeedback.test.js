import test from 'node:test'
import assert from 'node:assert/strict'
import { expenseReviewError, expenseReviewTarget } from './expenseReviewFeedback.js'

test('검증·권한·충돌 거절에는 서버의 수정 안내만 표시한다', () => {
  for (const status of [400, 401, 403, 404, 409, 422, 429]) assert.equal(expenseReviewError({ status, message: '분류를 확인해 주세요.' }), '분류를 확인해 주세요.')
})

test('응답 유실·시간 초과·서버 실패에는 저장 여부 확인 경로를 함께 표시한다', () => {
  for (const status of [undefined, 0, 408, 500, 503]) assert.match(expenseReviewError({ status, message: '실패' }), /실패.*새로고침/)
  assert.match(expenseReviewError(null), /다시 시도/)
})

test('분류·생성·기존 비용 연결 결과는 같은 출금 카드에 표시한다', () => {
  for (const command of [{ type: 'classifyBank', bankId: 12 }, { type: 'bankCreate', bankId: '12' }, { type: 'bankLink', id: 99, bankId: 12 }]) assert.equal(expenseReviewTarget(command), 'bank:12')
  assert.notEqual(expenseReviewTarget({ bankId: 13 }), 'bank:12')
})

test('중복 확인·제외 결과는 비용 패널에 표시하고 대상 없는 안내는 구분한다', () => {
  assert.equal(expenseReviewTarget({ type: 'duplicate', id: 7 }), 'expense:7')
  assert.equal(expenseReviewTarget({ type: 'status', id: '7' }), 'expense:7')
  assert.equal(expenseReviewTarget({ type: 'confirm' }), null)
})
