import { useStore } from 'zustand'
import { createStore } from 'zustand/vanilla'
import { createJSONStorage, persist } from 'zustand/middleware'

/** 기기별 표시 선호만 저장한다. 경유 기능·열림 상태·회원·매장 자료는 저장하지 않는다. */
export function createAiAssistantStore(storage = createJSONStorage(() => localStorage)) {
  return createStore(persist((set) => ({
    isAssistantEnabled: true,
    setAssistantEnabled: (enabled) => set({ isAssistantEnabled: Boolean(enabled) }),
  }), {
    name: 'nansogong-ai-assistant', storage,
    partialize: (state) => ({ isAssistantEnabled: state.isAssistantEnabled }),
    merge: (saved, current) => ({ ...current, isAssistantEnabled: typeof saved?.isAssistantEnabled === 'boolean' ? saved.isAssistantEnabled : true }),
  }))
}

const assistantStore = createAiAssistantStore()
export const useAiAssistantStore = (selector) => useStore(assistantStore, selector)
