// 🐻 화면을 떠나도 AI 작업이 끝나면 알려 주기 위한 상태
// - menuJobs: 진행 중인 신메뉴 추천 작업 번호 (회원 · 매장별). 앱을 껐다 켜도 이어서 확인하려고 localStorage 에 둔다
// - notice: AI 도우미 말풍선에 띄울 알림 한 건 (저장하지 않는다)
// - menuSheetOpen: 신메뉴 추천 팝업이 열려 있으면 결과를 팝업이 바로 보여 주므로 알림을 띄우지 않는다
import { create } from 'zustand'
import { createJSONStorage, persist } from 'zustand/middleware'

export const menuJobScope = (memberId, storeId) => (memberId && storeId ? `${memberId}:${storeId}` : null)

// 한 번 띄운 알림은 다시 띄우지 않는다 (같은 작업 결과를 여러 번 읽어도)
const shownNoticeIds = new Set()

export const useAiJobNoticeStore = create(persist((set) => ({
  menuJobs: {},
  notice: null,
  menuSheetOpen: false,
  rememberMenuJob: (scope, jobId) => scope && set((state) => ({ menuJobs: { ...state.menuJobs, [scope]: jobId } })),
  forgetMenuJob: (scope, jobId) => set((state) => {
    if (!scope || (jobId != null && state.menuJobs[scope] !== jobId)) return state
    const rest = { ...state.menuJobs }
    delete rest[scope]
    return { menuJobs: rest }
  }),
  showNotice: (notice) => {
    if (shownNoticeIds.has(notice.id)) return
    shownNoticeIds.add(notice.id)
    set({ notice })
  },
  clearNotice: () => set({ notice: null }),
  setMenuSheetOpen: (open) => set({ menuSheetOpen: Boolean(open) }),
}), {
  name: 'nansogong-ai-job-notice',
  storage: createJSONStorage(() => localStorage),
  partialize: (state) => ({ menuJobs: state.menuJobs }),
  merge: (saved, current) => ({ ...current, menuJobs: saved?.menuJobs && typeof saved.menuJobs === 'object' ? saved.menuJobs : {} }),
}))
