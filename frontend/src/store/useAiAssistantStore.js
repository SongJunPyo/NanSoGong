import { useStore } from 'zustand'
import { createStore } from 'zustand/vanilla'
import { createJSONStorage, persist } from 'zustand/middleware'

const DEFAULT_DOCK = { side: 'right', ratio: 0.75 }
const normalizeDock = (dock) => ({
  side: dock?.side === 'left' ? 'left' : 'right',
  ratio: Number.isFinite(dock?.ratio) ? Math.min(1, Math.max(0, dock.ratio)) : DEFAULT_DOCK.ratio,
})

/** 기기별 표시 선호만 저장한다. 경유 기능·열림 상태·회원·매장 자료는 저장하지 않는다. */
export function createAiAssistantStore(storage = createJSONStorage(() => localStorage)) {
  return createStore(persist((set) => ({
    isAssistantEnabled: true,
    assistantDock: DEFAULT_DOCK,
    setAssistantEnabled: (enabled) => set({ isAssistantEnabled: Boolean(enabled) }),
    setAssistantDock: (dock) => set({ assistantDock: normalizeDock(dock) }),
  }), {
    name: 'nansogong-ai-assistant', storage,
    partialize: (state) => ({ isAssistantEnabled: state.isAssistantEnabled, assistantDock: state.assistantDock }),
    merge: (saved, current) => ({ ...current,
      isAssistantEnabled: typeof saved?.isAssistantEnabled === 'boolean' ? saved.isAssistantEnabled : true,
      assistantDock: normalizeDock(saved?.assistantDock),
    }),
  }))
}

const assistantStore = createAiAssistantStore()
export const useAiAssistantStore = (selector) => useStore(assistantStore, selector)
