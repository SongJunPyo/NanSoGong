import test from 'node:test'
import assert from 'node:assert/strict'
import { createLockApi, deviceReleased, lockDeviceId } from './lock-server.js'

const recorder = (reply = {}) => {
  const calls = []
  const api = createLockApi(async (path, options = {}) => {
    calls.push({ path, method: options.method ?? 'GET', body: options.body ? JSON.parse(options.body) : undefined })
    return reply
  })
  return { api, calls }
}

test('잠금 설정은 정해진 화면만 정해진 순서로 보낸다', async () => {
  const { api, calls } = recorder()
  await api.getLock()
  await api.saveLockSettings({ enabled: 1, screens: ['COUPON', 'UNKNOWN', 'INVENTORY'], memberId: 99 })
  assert.deepEqual(calls, [
    { path: '/me/lock', method: 'GET', body: undefined },
    { path: '/me/lock/settings', method: 'PUT', body: { enabled: true, screens: ['INVENTORY', 'COUPON'] } },
  ])
})

test('잠금 비밀번호 설정 · 확인 · 기기 등록 · 해제 · 간편 로그인 경로', async () => {
  const { api, calls } = recorder()
  const key = `${'a'.repeat(8)}-aaaa-aaaa-aaaa-${'a'.repeat(12)}.${'b'.repeat(43)}`
  await api.changeLockPin({ password: '계정비밀번호', pin: '482915', extra: 'x' })
  await api.verifyLockPin('482915')
  await api.listLockDevices()
  await api.registerLockDevice()
  await api.removeLockDevice(key)
  await api.removeLockDevice(lockDeviceId(key))
  await api.pinLogin({ deviceKey: key, pin: '482915' })
  assert.deepEqual(calls.map(({ path, method }) => `${method} ${path}`), [
    'PUT /me/lock/pin', 'POST /me/lock/verifications', 'GET /me/lock/devices', 'POST /me/lock/devices',
    `DELETE /me/lock/devices/${key.slice(0, 36)}`, `DELETE /me/lock/devices/${key.slice(0, 36)}`, 'POST /auth/pin-login',
  ])
  assert.deepEqual(calls[0].body, { password: '계정비밀번호', pin: '482915' })
  assert.equal(calls[3].body, undefined)
  assert.deepEqual(calls[6].body, { deviceKey: key, pin: '482915', rememberMe: false })
  assert.equal(lockDeviceId(null), null)
})

test('등록이 풀린 응답(401 · 403)만 기기 키를 지우게 한다', () => {
  assert.equal(deviceReleased({ status: 401 }), true)
  assert.equal(deviceReleased({ status: 403 }), true)
  assert.equal(deviceReleased({ status: 400 }), false)
  assert.equal(deviceReleased({ code: 'NETWORK' }), false)
})
