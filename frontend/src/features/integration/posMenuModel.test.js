import assert from 'node:assert/strict'
import test from 'node:test'
import { mappingChoices, pageAfterShrink, posConnectionSummary, sameIntegration } from './posMenuModel.js'

test('목록이 줄어 지금 페이지가 없어지면 남은 마지막 페이지로 옮긴다', () => {
  assert.equal(pageAfterShrink(1, 1), 0) // 미연결 51개 → 50개: 2페이지가 없어짐
  assert.equal(pageAfterShrink(3, 2), 1)
  assert.equal(pageAfterShrink(1, 2), null) // 그대로
  assert.equal(pageAfterShrink(0, 1), null)
  assert.equal(pageAfterShrink(0, 0), 0) // 빈 목록은 0페이지 (바뀌지 않음)
  assert.equal(pageAfterShrink(2, 0), 0)
  assert.equal(pageAfterShrink(1, undefined), null)
})

test('이전 목록은 같은 POS 계정일 때만 잠깐 보여 준다', () => {
  assert.equal(sameIntegration(7, 7), true)
  assert.equal(sameIntegration(7, 8), false)
  assert.equal(sameIntegration(undefined, 7), false)
})

test('직접 고르기 목록은 불러오는 중 · 실패 · 실제 빈 목록을 구분한다', () => {
  const base = { posOptionCode: '' }
  const option = { posOptionCode: 'O001' }
  assert.equal(mappingChoices(base, { data: undefined }).state, 'loading')
  const failed = mappingChoices(base, { error: new Error('서버 오류 (503)'), data: undefined })
  assert.deepEqual([failed.state, failed.message], ['error', '서버 오류 (503)'])
  assert.equal(mappingChoices(base, { data: [] }).state, 'empty')
  const menus = [
    { id: 1, name: '아메리카노', options: [{ id: 11, name: '샷 추가', saleStatus: 'ON_SALE' }, { id: 12, name: '시럽', saleStatus: 'INACTIVE' }] },
    { id: 2, name: '지운 메뉴', deletedAt: '2026-11-30T00:00:00Z', options: [{ id: 21, name: '휘핑', saleStatus: 'ON_SALE' }] },
  ]
  assert.deepEqual(mappingChoices(base, { data: menus }), { state: 'ready', choices: [{ id: 1, label: '아메리카노' }] })
  assert.deepEqual(mappingChoices(option, { data: menus }).choices, [{ id: 11, label: '아메리카노 · 샷 추가' }])
  assert.equal(mappingChoices(option, { data: [{ id: 3, name: '라떼', options: [] }] }).state, 'empty')
})

test('설정 목록의 POS 서비스 연동 요약: 지원하는 POS(토스 1곳) 중 연결된 수', () => {
  assert.equal(posConnectionSummary([{ status: 'CONNECTED' }]), '1/1 연결')
  assert.equal(posConnectionSummary([{ status: 'DISCONNECTED' }, { status: 'CONNECTED' }]), '1/1 연결')
  assert.equal(posConnectionSummary([{ status: 'DISCONNECTED' }]), '0/1 연결')
  assert.equal(posConnectionSummary([]), '0/1 연결')
  assert.equal(posConnectionSummary([{ status: 'EXPIRED' }]), '0/1 연결 · 확인 필요')
  assert.equal(posConnectionSummary([{ status: 'ERROR' }]), '0/1 연결 · 확인 필요')
  assert.equal(posConnectionSummary(undefined), '')
})
