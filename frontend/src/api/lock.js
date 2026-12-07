import { request } from './client.js'
import { createLockApi } from './lock-server.js'

export { LOCK_SCREENS, deviceReleased, lockDeviceId } from './lock-server.js'
export const { getLock, saveLockSettings, changeLockPin, verifyLockPin, listLockDevices, registerLockDevice, removeLockDevice, pinLogin } = createLockApi(request)

// 간편 로그인 기기 키. 로그아웃해도 남아야 하므로 localStorage 에 둔다.
// 키만으로는 로그인할 수 없고 잠금 비밀번호가 함께 필요하다 (5번 틀리면 서버가 등록을 푼다)
const DEVICE_KEY = 'nansogong.lockDeviceKey'
export const lockDevice = {
  get: () => { try { return localStorage.getItem(DEVICE_KEY) } catch { return null } },
  save: (key) => { try { localStorage.setItem(DEVICE_KEY, key) } catch { /* 저장할 수 없으면 간편 로그인만 쓰지 못한다 */ } },
  forget: () => { try { localStorage.removeItem(DEVICE_KEY) } catch { /* 이미 없다 */ } },
}
