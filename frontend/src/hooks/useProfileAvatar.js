import { useSyncExternalStore } from 'react'
import dalba from '@/assets/profile/dalba.png'
import pinkChick from '@/assets/profile/pink-chick.png'
import blueBee from '@/assets/profile/blue-bee.png'
import pinkBee from '@/assets/profile/pink-bee.png'
import blueBear from '@/assets/profile/blue-bear.png'
import brownBear from '@/assets/profile/brown-bear.png'

export const PROFILE_AVATARS = [
  { id: 'dalba', label: '달바', src: dalba },
  { id: 'pink-chick', label: '분홍 병아리', src: pinkChick },
  { id: 'blue-bee', label: '파란 벌', src: blueBee },
  { id: 'pink-bee', label: '분홍 벌', src: pinkBee },
  { id: 'blue-bear', label: '파란 곰', src: blueBear },
  { id: 'brown-bear', label: '갈색 곰', src: brownBear },
]
const DEFAULT_AVATAR = PROFILE_AVATARS[0]
const CHANGED = 'nansogong-profile-avatar-change'
const storageKey = (memberId) => `nansogong-profile-avatar:${memberId}`

function readAvatar(memberId) {
  if (!memberId) return DEFAULT_AVATAR
  try {
    const saved = window.localStorage.getItem(storageKey(memberId))
    return PROFILE_AVATARS.find((avatar) => avatar.id === saved) ?? DEFAULT_AVATAR
  } catch {
    return DEFAULT_AVATAR
  }
}

function subscribe(listener) {
  window.addEventListener('storage', listener)
  window.addEventListener(CHANGED, listener)
  return () => {
    window.removeEventListener('storage', listener)
    window.removeEventListener(CHANGED, listener)
  }
}

/** 설정과 홈에서 같은 회원별 로컬 선택값을 읽는다. 프로필 API는 호출하지 않는다. */
export function useProfileAvatar(memberId) {
  const avatar = useSyncExternalStore(subscribe, () => readAvatar(memberId), () => DEFAULT_AVATAR)
  const selectAvatar = (next) => {
    if (!memberId || !PROFILE_AVATARS.some((option) => option.id === next.id)) return
    window.localStorage.setItem(storageKey(memberId), next.id)
    window.dispatchEvent(new Event(CHANGED))
  }
  return { avatar, selectAvatar }
}
