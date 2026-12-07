// 🐻 화면을 떠나도 AI 작업이 끝나면 알려 주기 위한 상태 (신메뉴 추천 · 쿠폰 추천 · 매출 진단)
// - jobs: 진행 중인 AI 작업 번호 (회원 · 매장별, 종류마다 최근 하나). 앱을 껐다 켜도 이어서 확인하려고 localStorage 에 둔다
// - notice: AI 도우미 말풍선에 띄울 알림 한 건 (저장하지 않는다)
// - openSheets: 지금 열려 있는 AI 추천 팝업. 열려 있으면 결과를 팝업이 바로 보여 주므로 알림을 띄우지 않는다
import { useEffect } from 'react'
import { create } from 'zustand'
import { createJSONStorage, persist } from 'zustand/middleware'

/** AI 작업 종류 → 결과를 보여 주는 팝업 · 알림 문구 · 결과 화면 */
export const AI_JOB_KINDS = {
  MENU: {
    sheet: 'MENU',
    done: 'AI 신메뉴 추천이 도착했어요', doneBody: '추천 메뉴와 레시피 초안을 확인해 보세요.',
    failed: 'AI 신메뉴 추천을 만들지 못했어요', failedBody: '메뉴 화면에서 다시 추천받아 주세요.',
    link: (job) => (job.status === 'SUCCEEDED' && job.suggestionId ? `/menu/recommendations?suggestionId=${job.suggestionId}` : '/menu/recommendations#ai-menu-recommendations'),
  },
  COUPON: {
    sheet: 'COUPON',
    done: 'AI 쿠폰 추천이 도착했어요', doneBody: '추천 쿠폰의 조건과 예산을 확인해 보세요.',
    failed: 'AI 쿠폰 추천을 만들지 못했어요', failedBody: '쿠폰 화면에서 다시 추천받아 주세요.',
    link: (job) => (job.status === 'SUCCEEDED' && job.suggestionId ? `/promotions/${job.suggestionId}` : '/benefits#ai-benefit-recommendations'),
  },
  SALES_DIAGNOSIS: {
    sheet: 'SALES',
    done: 'AI 매출 진단이 끝났어요', doneBody: '매출이 바뀐 원인을 확인해 보세요.',
    failed: 'AI 매출 진단을 마치지 못했어요', failedBody: '금융 화면에서 다시 진단받아 주세요.',
    link: () => '/finance#ai-sales-analysis',
  },
  SALES_ACTIONS: {
    sheet: 'SALES',
    done: 'AI 운영 제안이 도착했어요', doneBody: '매출 진단에 맞춘 운영 제안을 확인해 보세요.',
    failed: 'AI 운영 제안을 만들지 못했어요', failedBody: '금융 화면의 AI 매출 진단에서 다시 받아 주세요.',
    link: () => '/finance#ai-sales-analysis',
  },
}

export const aiJobScope = (memberId, storeId) => (memberId && storeId ? `${memberId}:${storeId}` : null)

/** 끝난 작업 → 알림 (같은 작업은 같은 id) */
export function aiJobNotice(kind, job) {
  const config = AI_JOB_KINDS[kind]
  if (!config) return null
  const ok = job.status === 'SUCCEEDED'
  return { id: `job:${job.jobId}`, title: ok ? config.done : config.failed, body: ok ? config.doneBody : config.failedBody, link: config.link(job) }
}

// 한 번 띄운 알림은 다시 띄우지 않는다 (같은 작업 결과를 여러 번 읽어도)
const shownNoticeIds = new Set()

export const useAiJobNoticeStore = create(persist((set) => ({
  jobs: {},
  notice: null,
  openSheets: {},
  /** 같은 종류의 이전 작업은 지운다 (같은 매장에서 종류마다 하나씩 돈다) */
  rememberJob: (scope, kind, jobId) => scope && jobId != null && set((state) => ({
    jobs: { ...state.jobs, [scope]: [...(state.jobs[scope] ?? []).filter((entry) => entry.kind !== kind), { kind, jobId }] },
  })),
  forgetJob: (scope, jobId) => set((state) => {
    const list = state.jobs[scope]
    if (!list?.some((entry) => entry.jobId === jobId)) return state
    const rest = list.filter((entry) => entry.jobId !== jobId)
    const jobs = { ...state.jobs, [scope]: rest }
    if (!rest.length) delete jobs[scope]
    return { jobs }
  }),
  forgetKind: (scope, kind) => set((state) => {
    const list = state.jobs[scope]
    if (!list?.some((entry) => entry.kind === kind)) return state
    return { jobs: { ...state.jobs, [scope]: list.filter((entry) => entry.kind !== kind) } }
  }),
  showNotice: (notice) => {
    if (!notice || shownNoticeIds.has(notice.id)) return
    shownNoticeIds.add(notice.id)
    set({ notice })
  },
  clearNotice: () => set({ notice: null }),
  setSheetOpen: (sheet, open) => set((state) => ({ openSheets: { ...state.openSheets, [sheet]: Boolean(open) } })),
}), {
  name: 'nansogong-ai-job-notice',
  storage: createJSONStorage(() => localStorage),
  partialize: (state) => ({ jobs: state.jobs }),
  merge: (saved, current) => ({ ...current, jobs: saved?.jobs && typeof saved.jobs === 'object' ? saved.jobs : {} }),
}))

/** 이 매장에서 기기에 남은 그 종류의 작업 번호 (없으면 null) */
export const savedJobId = (state, scope, kind) => state.jobs[scope]?.find((entry) => entry.kind === kind)?.jobId ?? null

/** AI 추천 팝업이 열려 있는 동안 알리지 않게 표시한다 */
export function useAiSheetOpen(sheet, open) {
  const setSheetOpen = useAiJobNoticeStore((state) => state.setSheetOpen)
  useEffect(() => {
    setSheetOpen(sheet, open)
    return () => setSheetOpen(sheet, false)
  }, [setSheetOpen, sheet, open])
}
