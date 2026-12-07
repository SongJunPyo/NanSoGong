import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import * as lock from '@/api/lock'
import { useAuthStore } from '@/store/useAuthStore'

const lockKey = (memberId, epoch) => ['lock', memberId, epoch]

/** 민감 정보 잠금 설정 (회원별) */
export function useLockSettings({ enabled = true } = {}) {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  return useQuery({ queryKey: lockKey(memberId, epoch), queryFn: lock.getLock, enabled: Boolean(memberId) && enabled, retry: false })
}

/** 설정 저장 · 잠금 비밀번호 변경은 둘 다 새 설정을 돌려준다 → 캐시에 바로 넣는다 */
function useLockMutation(key, mutationFn) {
  const cache = useQueryClient()
  return useMutation({
    mutationKey: ['lock', key], retry: false, gcTime: 0,
    mutationFn: async (input) => {
      const { user, sessionEpoch } = useAuthStore.getState()
      return { settings: await mutationFn(input), memberId: user?.memberId, epoch: sessionEpoch }
    },
    onSuccess: ({ settings, memberId, epoch }) => {
      const current = useAuthStore.getState()
      if (current.user?.memberId === memberId && current.sessionEpoch === epoch) cache.setQueryData(lockKey(memberId, epoch), settings)
    },
  })
}

export const useSaveLockSettings = () => useLockMutation('settings', lock.saveLockSettings)
export const useChangeLockPin = () => useLockMutation('pin', lock.changeLockPin)
