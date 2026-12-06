import test from 'node:test'
import assert from 'node:assert/strict'
import { connectedMessage } from './mallConnectModel.js'

test('쇼핑몰 연결 완료 문구: 받침에 맞는 조사 (#465)', () => {
  assert.equal(connectedMessage('새벽곳간'), '새벽곳간을 연결했어요.')
  assert.equal(connectedMessage('한바구니'), '한바구니를 연결했어요.')
  assert.equal(connectedMessage('mall'), 'mall을(를) 연결했어요.')
  assert.equal(connectedMessage(''), '쇼핑몰을 연결했어요.')
})
