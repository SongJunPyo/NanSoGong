// 민감 정보 잠금 (#526). HTTP 경계를 주입해 실제 API 계약을 테스트한다.
export const LOCK_SCREENS = ['INVENTORY', 'MENU', 'FINANCE', 'COUPON']

export function createLockApi(request) {
  const send = (path, method, input) => request(path, { method, ...(input ? { body: JSON.stringify(input) } : {}) })
  return {
    getLock: () => request('/me/lock'),
    saveLockSettings: ({ enabled, screens }) => send('/me/lock/settings', 'PUT', {
      enabled: Boolean(enabled), screens: LOCK_SCREENS.filter((screen) => screens.includes(screen)),
    }),
    // 계정 비밀번호를 함께 보낸다. 바꾸면 서버가 등록 기기를 모두 푼다
    changeLockPin: ({ password, pin }) => send('/me/lock/pin', 'PUT', { password, pin }),
    verifyLockPin: (pin) => send('/me/lock/verifications', 'POST', { pin }),
    // 등록한 기기 목록 (90일 동안 쓰지 않은 기기는 서버가 빼고 준다)
    listLockDevices: () => request('/me/lock/devices'),
    registerLockDevice: () => send('/me/lock/devices', 'POST'),
    // 기기 키나 기기 ID 를 받는다. 기기 키 앞 36자가 기기 ID 다
    removeLockDevice: (device) => send(`/me/lock/devices/${encodeURIComponent(lockDeviceId(device))}`, 'DELETE'),
    pinLogin: ({ deviceKey, pin, rememberMe = false }) => send('/auth/pin-login', 'POST', { deviceKey, pin, rememberMe }),
  }
}

/** 기기 키("<기기 ID>.<비밀값>")에서 기기 ID 만 꺼낸다 */
export const lockDeviceId = (device) => (device ? device.slice(0, 36) : null)

/** 간편 로그인을 더 쓸 수 없는 응답: 기기 등록이 없거나 풀렸다(401) · 5번 틀렸다(403) */
export const deviceReleased = (error) => error?.status === 401 || error?.status === 403
