// 민감 정보 잠금 (#526). HTTP 경계를 주입해 실제 API 계약을 테스트한다.
export const LOCK_SCREENS = ['SALES', 'SALES_ANALYSIS', 'COUPON']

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
    registerLockDevice: () => send('/me/lock/devices', 'POST'),
    removeLockDevice: (deviceKey) => send(`/me/lock/devices/${encodeURIComponent(deviceKey.slice(0, 36))}`, 'DELETE'),
    pinLogin: ({ deviceKey, pin, rememberMe = false }) => send('/auth/pin-login', 'POST', { deviceKey, pin, rememberMe }),
  }
}

/** 간편 로그인을 더 쓸 수 없는 응답: 기기 등록이 없거나 풀렸다(401) · 5번 틀렸다(403) */
export const deviceReleased = (error) => error?.status === 401 || error?.status === 403
