// 민감 정보 잠금을 푼 로그인 세션. 로그인 · 로그아웃으로 sessionEpoch 가 바뀌면 다시 잠긴다 (#526)
import { create } from 'zustand'

export const useLockStore = create((set) => ({
  unlockedEpoch: null,
  unlock: (epoch) => set({ unlockedEpoch: epoch }),
}))
