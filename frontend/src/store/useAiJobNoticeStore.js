// 🐻 화면을 떠나도 AI 작업이 끝나면 알려 주기 위한 상태 (신메뉴 추천 · 쿠폰 추천 · 매출 진단 · 발주 추천 · 주문서 만들기 · 레시피 초안 · 메뉴 개선)
// - jobs: 진행 중인 AI 작업 번호 (회원 · 매장별). 종류마다 최근 하나, 품목 · 발주 · 메뉴마다 따로 도는 종류(multiple)는 여러 개.
//   앱을 껐다 켜도 이어서 확인하려고 localStorage 에 둔다. 주문서 만들기는 AI 작업 번호 대신 발주 번호를 둔다 (source: 'order')
//   링크에 필요한 값(레시피 초안의 메뉴 번호 menuId)은 작업 조회 응답에 없어서 기록에 같이 남긴다
// - notice: AI 도우미 말풍선에 띄울 알림 한 건 (저장하지 않는다)
// - openSheets: 지금 열려 있는 AI 추천 팝업. 열려 있으면 결과를 팝업이 바로 보여 주므로 알림을 띄우지 않는다
// - unreachable: 조회가 실패해(403 · 404 외) 앱을 다시 열 때까지 확인을 멈춘 작업 (저장하지 않는다). 진행 중 안내에서 뺀다
import { useEffect } from 'react'
import { create } from 'zustand'
import { createJSONStorage, persist } from 'zustand/middleware'
import { AGENT_JOB_FINISHED } from '../utils/agentJob.js'
import { jobFailText } from '../features/purchase/suggestionModel.js'

/** 매출 진단 기간 (진단 · 운영 제안 작업 기록에 같이 남긴다) */
export const SALES_SHEET_PERIOD_KEYS = ['from', 'to', 'compareFrom', 'compareTo']

/** 금융 화면에서 그 기간의 AI 매출 진단 팝업을 바로 연다 (aiSheet). 이미 금융 화면이어도 주소가 바뀌어 열린다 */
function salesSheetLink(sheet, entry) {
  const params = new URLSearchParams({ aiSheet: sheet })
  for (const key of SALES_SHEET_PERIOD_KEYS) if (entry?.[key]) params.set(key, entry[key])
  return `/finance?${params}#ai-sales-analysis`
}

/** AI 작업 종류 → 결과를 보여 주는 팝업 · 알림 문구 · 결과 화면 */
export const AI_JOB_KINDS = {
  MENU: {
    sheet: 'MENU',
    // working: 도는 동안 AI 도우미 말풍선에 띄우는 문구 (있는 종류만 진행 중 안내 · 땀 흘리는 캐릭터를 보여 준다)
    working: 'AI가 신메뉴를 찾고 있어요',
    done: 'AI 신메뉴 추천이 도착했어요', doneBody: '추천 메뉴와 레시피 초안을 확인해 보세요.',
    failed: 'AI 신메뉴 추천을 만들지 못했어요', failedBody: '메뉴 화면에서 다시 추천받아 주세요.',
    link: (job) => (job.status === 'SUCCEEDED' && job.suggestionId ? `/menu/recommendations?suggestionId=${job.suggestionId}` : '/menu/recommendations#ai-menu-recommendations'),
  },
  COUPON: {
    sheet: 'COUPON',
    working: 'AI가 쿠폰을 고르고 있어요',
    done: 'AI 쿠폰 추천이 도착했어요', doneBody: '추천 쿠폰의 조건과 예산을 확인해 보세요.',
    failed: 'AI 쿠폰 추천을 만들지 못했어요', failedBody: '쿠폰 화면에서 다시 추천받아 주세요.',
    link: (job) => (job.status === 'SUCCEEDED' && job.suggestionId ? `/promotions/${job.suggestionId}` : '/benefits#ai-benefit-recommendations'),
  },
  SALES_DIAGNOSIS: {
    sheet: 'SALES',
    working: 'AI가 매출을 진단하고 있어요',
    done: 'AI 매출 진단이 끝났어요', doneBody: '매출이 바뀐 원인을 확인해 보세요.',
    failed: 'AI 매출 진단을 마치지 못했어요', failedBody: '금융 화면에서 다시 진단받아 주세요.',
    link: (job, ok, entry) => salesSheetLink('diagnosis', entry),
  },
  SALES_ACTIONS: {
    sheet: 'SALES',
    working: 'AI가 운영 제안을 만들고 있어요',
    done: 'AI 운영 제안이 도착했어요', doneBody: '매출 진단에 맞춘 운영 제안을 확인해 보세요.',
    failed: 'AI 운영 제안을 만들지 못했어요', failedBody: '금융 화면의 AI 매출 진단에서 다시 받아 주세요.',
    // 실패면 첫 장을 연다. 둘째 장을 열면 실패한 작업을 모르는 카드가 운영 제안을 결과 없음으로 보고 새로 요청한다
    link: (job, ok, entry) => salesSheetLink(ok ? 'actions' : 'diagnosis', entry),
  },
  // [발주 추천 받기] — 품목마다 작업이 따로 돈다. 성공이어도 제안 번호가 없으면 실패로 본다 (suggestionModel.jobView 와 같다)
  PURCHASE: {
    sheet: 'PURCHASE', multiple: true,
    working: 'AI가 살 곳을 찾고 있어요',
    done: 'AI 발주 제안이 도착했어요', doneBody: '살 곳과 수량을 확인하고 승인해 주세요.',
    failed: 'AI가 살 곳을 찾지 못했어요', failedBody: '품목 화면에서 다시 [발주 추천 받기]를 눌러 주세요.',
    // 조회가 멈춘 실패(쇼핑몰 로그인 필요 · 조회 오류)는 찾는 중 화면과 같은 문구로 원인을 알린다. 로그인 필요면 쇼핑몰 연결 화면으로
    failure: (job) => (STOPPED_PURCHASE.includes(job.errorCode) ? jobFailText(job.errorCode) : null),
    ok: (job) => job.status === 'SUCCEEDED' && Boolean(job.suggestionId),
    link: (job, ok) => (ok ? `/orders/recommendation/${job.suggestionId}` : job.errorCode === 'MALL_AUTH_REQUIRED' ? '/settings/integrations/malls' : '/inventory'),
  },
  // [주문서 만들기] — 발주 상세(GET …/purchase-orders/{id})의 checkout.state 를 본다. CREATING 이 끝나면 알린다
  CHECKOUT: {
    sheet: 'CHECKOUT', multiple: true, source: 'order',
    working: '주문서를 만들고 있어요',
    done: '주문서가 준비됐어요', doneBody: '쇼핑몰 화면에서 금액을 확인하고 결제해 주세요.',
    failed: '주문서를 만들지 못했어요', failedBody: '주문 대기에서 다시 만들어 주세요.',
    finished: (order) => order?.checkout?.state !== 'CREATING',
    ok: (order) => Boolean(order?.checkout) && order.checkout.state !== 'FAILED',
    // 실패하면 checkoutId 가 없어 같은 발주의 다음 실패와 id 가 겹친다 → 시작 시각을 넣어 시도마다 다른 id 로 만든다
    noticeId: (order, entry) => `checkout:${order.id}:${entry?.startedAt != null ? `${entry.startedAt}:` : ''}${order.checkout?.checkoutId ?? order.checkout?.state ?? 'none'}`,
    link: (order, ok) => (ok ? `/orders/checkout?order=${order.id}` : '/orders/queue'),
  },
  // 기본 메뉴의 AI 레시피 초안 — 메뉴마다 따로 돈다. 성공이면 수정 화면이 그 작업의 초안을 채운다 (draftJob).
  // 옵션 초안은 끝난 뒤 다시 볼 화면이 없어 기억하지 않는다 (#585)
  RECIPE_DRAFT: {
    sheet: 'RECIPE_DRAFT', multiple: true,
    working: 'AI가 레시피 초안을 쓰고 있어요',
    done: 'AI 레시피 초안이 도착했어요', doneBody: '메뉴 수정 화면에서 초안을 확인하고 저장해 주세요.',
    failed: 'AI 레시피 초안을 만들지 못했어요', failedBody: '메뉴 수정 화면에서 다시 받아 주세요.',
    ok: (job) => job.status === 'SUCCEEDED' && Boolean(job.suggestionId),
    link: (job, ok, entry) => (entry?.menuId == null ? '/menu' : `/menu/${entry.menuId}/edit${ok ? `?draftJob=${job.jobId}` : ''}`),
  },
  // AI 메뉴 개선 추천 — 메뉴마다 따로 돈다. 팝업을 열면 새 추천이 보인다. 매일 05:00 자동 시작 작업은 화면이 몰라 기억하지 않는다
  MENU_IMPROVE: {
    sheet: 'MENU_IMPROVE', multiple: true,
    done: 'AI 메뉴 개선 추천이 도착했어요', doneBody: '메뉴 분석의 AI 메뉴 개선에서 확인해 보세요.',
    failed: 'AI 메뉴 개선 추천을 만들지 못했어요', failedBody: '메뉴 분석의 AI 메뉴 개선에서 다시 확인해 주세요.',
    working: 'AI가 메뉴 개선점을 찾고 있어요',
    ok: (job) => job.status === 'SUCCEEDED' && Boolean(job.suggestionId),
    link: () => '/menu/analysis#menu-improve',
  },
}

/** 조회 결과가 끝난 상태인가 (AI 작업은 공통 상태, 주문서는 만드는 중이 아니면) */
export function aiJobFinished(kind, data) {
  const config = AI_JOB_KINDS[kind]
  if (!config || !data) return false
  return config.finished ? config.finished(data) : AGENT_JOB_FINISHED.includes(data.status)
}

// 발주 추천 작업이 상품 조회에서 멈춘 실패 코드 (후보 없음 GENERATION_FAILED 와 다르다)
const STOPPED_PURCHASE = ['MALL_AUTH_REQUIRED', 'LOOKUP_FAILED']

export const aiJobScope = (memberId, storeId) => (memberId && storeId ? `${memberId}:${storeId}` : null)

/** 끝난 작업 → 알림 (같은 작업은 같은 id). entry = 기기에 남긴 작업 (시작 시각) */
export function aiJobNotice(kind, job, entry) {
  const config = AI_JOB_KINDS[kind]
  if (!config) return null
  const ok = config.ok ? config.ok(job) : job.status === 'SUCCEEDED'
  const failure = !ok && config.failure ? config.failure(job) : null // 실패 원인별 문구 (없으면 종류의 기본 실패 문구)
  return {
    id: config.noticeId ? config.noticeId(job, entry) : `job:${job.jobId}`,
    title: ok ? config.done : failure?.title ?? config.failed, body: ok ? config.doneBody : failure?.description ?? config.failedBody,
    link: config.link(job, ok, entry),
  }
}

const sameEntry = (entry, kind, jobId) => entry.kind === kind && String(entry.jobId) === String(jobId)

/** 매장 · 종류 · 번호로 작업 하나를 가리키는 키 (unreachable 에 쓴다) */
export const aiJobKey = (scope, kind, jobId) => `${scope}|${kind}:${jobId}`

/** 작업 목록에 하나 더한다. 종류마다 하나만 도는 종류는 이전 것을 지우고, multiple 종류는 같은 번호만 바꾼다
 *   startedAt: 시작 시각 (같은 발주를 다시 만들 때 알림 id 를 나누려고)
 *   extra: 링크에 쓸 값 (예: { menuId }). 종류 · 번호 · 시작 시각은 덮지 않는다 */
export function withJob(list = [], kind, jobId, startedAt, extra) {
  const keep = AI_JOB_KINDS[kind]?.multiple ? (entry) => !sameEntry(entry, kind, jobId) : (entry) => entry.kind !== kind
  return [...list.filter(keep), { ...extra, kind, jobId, ...(startedAt != null && { startedAt }) }]
}

/** 그 작업의 결과 화면 · 팝업이 열려 있는가 (종류 전체 sheet 또는 작업 하나 sheet:번호) */
export function aiJobSheetOpen(openSheets, kind, jobId) {
  const sheet = AI_JOB_KINDS[kind]?.sheet
  return Boolean(sheet && (openSheets[sheet] || openSheets[`${sheet}:${jobId}`]))
}

// 한 번 띄운 알림은 다시 띄우지 않는다 (같은 작업 결과를 여러 번 읽어도)
const shownNoticeIds = new Set()

export const useAiJobNoticeStore = create(persist((set) => ({
  jobs: {},
  notice: null,
  openSheets: {},
  unreachable: {},
  /** 같은 종류의 이전 작업은 지운다 (같은 매장에서 종류마다 하나씩 돈다). multiple 종류는 여러 개를 둔다.
   *  같은 번호로 다시 시작하면(주문서를 다시 만들 때) 조회 실패 표시도 지운다 */
  rememberJob: (scope, kind, jobId, extra) => scope && jobId != null && set((state) => {
    const key = aiJobKey(scope, kind, jobId)
    const unreachable = { ...state.unreachable }
    delete unreachable[key]
    return { jobs: { ...state.jobs, [scope]: withJob(state.jobs[scope], kind, jobId, Date.now(), extra) }, unreachable }
  }),
  /** 조회가 실패해 확인을 멈춘 작업 (AiJobAlerts). 기기 기록은 남겨 앱을 다시 열 때 확인한다 */
  markUnreachable: (scope, kind, jobId) => set((state) => {
    const key = aiJobKey(scope, kind, jobId)
    return state.unreachable[key] ? state : { unreachable: { ...state.unreachable, [key]: true } }
  }),
  /** 종류와 번호로 지운다 (AI 작업 번호와 발주 번호가 겹칠 수 있다) */
  forgetJob: (scope, kind, jobId) => set((state) => {
    const list = state.jobs[scope]
    if (!list?.some((entry) => sameEntry(entry, kind, jobId))) return state
    const rest = list.filter((entry) => !sameEntry(entry, kind, jobId))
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

/** 진행 중 안내를 띄울 작업 (working 문구가 있는 종류 중 가장 최근, 결과 팝업이 닫혀 있고 조회가 실패하지 않은 것). 없으면 null */
export function workingAiJob(state, scope) {
  const list = state.jobs[scope] ?? []
  for (let index = list.length - 1; index >= 0; index -= 1) {
    const entry = list[index]
    if (state.unreachable?.[aiJobKey(scope, entry.kind, entry.jobId)]) continue
    if (AI_JOB_KINDS[entry.kind]?.working && !aiJobSheetOpen(state.openSheets, entry.kind, entry.jobId)) return entry
  }
  return null
}

/** AI 추천 팝업 · 결과 화면이 열려 있는 동안 알리지 않게 표시한다 (작업 하나만이면 'PURCHASE:12' 처럼 번호를 붙인다) */
export function useAiSheetOpen(sheet, open) {
  const setSheetOpen = useAiJobNoticeStore((state) => state.setSheetOpen)
  useEffect(() => {
    setSheetOpen(sheet, open)
    return () => setSheetOpen(sheet, false)
  }, [setSheetOpen, sheet, open])
}
