// AI 쿠폰 추천(제안) 화면 표시 규칙 — 서버 코드 · 값을 한글 문구로 바꾸기만 한다. 계산 · 판단은 서버(검증 결과)를 쓴다.
// 모양: contracts/coupon-suggest/README.md (payload = 쿠폰 조건, evidence = stage · issues · validation · revisions)
import { formatCalendarDate, formatCashflowAmount, formatCashflowTime, todayDateKey } from '../../utils/format.js'
import { AGENT_JOB_FINISHED } from '../../utils/agentJob.js'

/** 추천 목록에 보여 줄 상태 (결정 전) */
export const OPEN_STATUSES = ['PENDING', 'NEEDS_FIX', 'ON_HOLD']

export const SUGGESTION_STATUS_LABEL = {
  PENDING: '승인 대기',
  NEEDS_FIX: '보완 필요',
  ON_HOLD: '보류',
  APPROVED: '승인함',
  REJECTED: '반려함',
  SUPERSEDED: '이전 버전',
  EXPIRED: '만료',
}

export const SUGGESTION_STATUS_TONE = { PENDING: 'amber', NEEDS_FIX: 'warn', ON_HOLD: 'gray', APPROVED: 'ok' }

export const CHANGE_SOURCE_LABEL = {
  AI_GENERATED: 'AI 추천',
  OWNER_EDITED: '사장님 수정',
  REGENERATE_REQUESTED: '다시 추천',
  REANALYZED: '다시 분석',
}

/** 재추천 결과에 명시된 요청 반영 문장만 안내로 옮긴다. 변경 사실을 새로 만들지 않는다. */
export function recommendationNotes(suggestion) {
  const reason = suggestion?.payload?.reason || suggestion?.summary || ''
  if (suggestion?.changeSource !== 'REGENERATE_REQUESTED') return { reason, changeNotice: '' }
  const sentences = reason.split(/(?<=[.!?])\s+|\n+/u).map((text) => text.trim()).filter(Boolean)
  const changePattern = /요청|재추천|다시 추천|(?:기존|이전)\s*추천|(?:변경|조정|수정|유지|반영)(?:했|하였)|줄였|늘렸|낮췄|높였|바꿨/u
  const changes = sentences.filter((text) => changePattern.test(text))
  const request = suggestion.changeReason?.trim()
  return {
    reason: sentences.filter((text) => !changePattern.test(text)).join(' '),
    changeNotice: changes.length ? changes.join(' ') : request ? `사장님 요청: ${request}` : '',
  }
}

export const POS_SYNC_LABEL = {
  PENDING: 'POS 반영 대기',
  SYNCED: 'POS 반영 완료',
  CHECKING: 'POS 반영 대기',
  FAILED: 'POS 반영 실패',
  UNSUPPORTED: 'POS 미지원',
}

export const POS_SYNC_STEPS = ['승인', '반영 요청', '반영 완료', '사용 집계']

/** POS 반영 시각 — 한국 시간 "12월 2일 16:03" (수신 기준 시각이 아니라 등록된 시각이라 "기준"을 붙이지 않는다). 없으면 null */
export function posSyncedAtText(timestamp) {
  if (!timestamp) return null
  return `${formatCalendarDate(todayDateKey(new Date(timestamp)))} ${formatCashflowTime(timestamp)}`
}

/**
 * POS 반영 결과(#227 · #393) → 화면 표시. 상태는 서버 값 그대로 쓰고 문구 · 단계만 정한다.
 * POS 반영 = 토스 POS 의 난소공 플러그인이 쿠폰을 받아 감. 보내기 전 확인을 통과하면 실행이 CHECKING(플러그인 대기)이 된다.
 * kind: done(완료) · waiting(확인 · 플러그인 대기, 자동으로 다시 읽음) · failed(재시도 가능)
 *       · blocked(기간 만료 · 조건 변경 — 다시 보내도 같아 새로 추천) · unsupported(예전 POS 등록 방식의 미지원)
 */
export function posSyncView(sync) {
  const status = sync?.posSyncStatus
  if (status === 'SYNCED') return { kind: 'done', title: 'POS에 쿠폰이\n등록됐어요', current: 3, failAt: -1 }
  if (status === 'FAILED' && sync.retryable === false) return { kind: 'blocked', title: 'POS에 등록하지\n않았어요', current: 2, failAt: 2 }
  if (status === 'FAILED') return { kind: 'failed', title: 'POS 등록에 실패했어요', current: 2, failAt: 2 }
  if (status === 'UNSUPPORTED') return { kind: 'unsupported', title: 'POS가 이 조건을\n지원하지 않아요', current: 2, failAt: 2 }
  if (status === 'CHECKING' || sync?.executionStatus === 'CHECKING') return { kind: 'waiting', title: 'POS가 쿠폰을\n받아 가기를 기다려요', current: 1, failAt: -1 }
  return { kind: 'waiting', title: 'POS에 보내기 전에\n조건을 확인하고 있어요', current: 1, failAt: -1 }
}

/** 승인 · 보류는 결정 전 상태에서만. 보완 필요는 조건이 검증을 통과하지 못해 승인할 수 없다 (domain.md 쿠폰 추천안 결정) */
export const canDecide = (suggestion) => ['PENDING', 'ON_HOLD'].includes(suggestion?.status)
export const canHold = (suggestion) => suggestion?.status === 'PENDING'

/**
 * 다시 추천 요청(#195): 쿠폰 추천의 검토 대기 · 보완 필요 · 보류. 최신 버전인지 · 지금 업무 키인지 · 진행 중 작업은 서버가 409 로 막는다
 */
export const canRegenerate = (suggestion) => suggestion?.suggestionType === 'COUPON' && OPEN_STATUSES.includes(suggestion.status)

/** 바꾸고 싶은 점 예시 (누르면 입력 칸에 넣는다). 목표 · 조건 칸 기준 (#258) */
export const REGENERATE_EXAMPLES = ['할인을 조금 줄여 주세요', '다른 시간대로 바꿔 주세요', '한가한 요일로 바꿔 주세요', '덜 팔리는 메뉴로 바꿔 주세요']
export const REGENERATE_MAX = 300

// ---- AI 작업 진행 (서버 currentStep 그대로, ai/app/graphs/coupon.py 노드 이름) ----

export const JOB_FINISHED = AGENT_JOB_FINISHED

const STEPS = [
  { key: 'load_context', label: '매출 · 메뉴 · 원가 확인' },
  { key: 'generate_condition', label: '쿠폰 조건 만들기' },
  { key: 'validate', label: '마진 · 예산 검증' },
  { key: 'save', label: '추천 정리' },
]
const STEP_INDEX = { load_context: 0, generate_condition: 1, validate: 2, revise: 2, save: 3 }

/**
 * 작업 상태 → AgentSteps 단계. 서버가 알려 준 단계까지만 완료로 보여 준다 (화면에서 진행을 지어내지 않는다).
 * 접수만 되고 보고가 없으면 모두 대기, 모르는 단계 이름이면 첫 단계를 진행 중으로 둔다.
 */
export function jobSteps(job) {
  const status = job?.status ?? 'PENDING'
  if (status === 'SUCCEEDED') return STEPS.map((step) => ({ label: step.label, status: 'done' }))
  const reported = job?.currentStep == null || job.currentStep === 'START' ? (status === 'RUNNING' ? 0 : -1) : (STEP_INDEX[job.currentStep] ?? 0)
  const failed = ['FAILED', 'CANCELED', 'SUPERSEDED'].includes(status)
  return STEPS.map((step, i) => ({
    label: step.label,
    status: i < reported ? 'done' : i === reported ? (failed ? 'failed' : 'active') : 'pending',
    detail: i === reported && job?.currentStep === 'revise' && !failed ? '검증에서 걸린 조건을 고치는 중이에요' : undefined,
  }))
}

const JOB_ERROR_MESSAGE = {
  TIMED_OUT: 'AI 추천이 제한 시간 안에 끝나지 않았어요. 다시 추천받아 주세요.',
  GENERATION_FAILED: 'AI 가 쿠폰 조건을 만들지 못했어요. 다시 추천받아 주세요.',
}

export function jobFailureMessage(job) {
  if (job?.status === 'CANCELED') return 'AI 추천이 취소됐어요.'
  if (job?.status === 'SUPERSEDED') return '더 새로운 추천 작업으로 바뀌었어요.'
  return JOB_ERROR_MESSAGE[job?.errorCode] ?? 'AI 추천을 끝내지 못했어요. 잠시 후 다시 추천받아 주세요.'
}

// ---- 쿠폰 조건 (payload) ----

const DAY_LABEL = { MON: '월', TUE: '화', WED: '수', THU: '목', FRI: '금', SAT: '토', SUN: '일' }
const DAY_ORDER = Object.keys(DAY_LABEL)
const WEEKDAYS = ['MON', 'TUE', 'WED', 'THU', 'FRI']

export const money = (value) => formatCashflowAmount(value)

/** AMOUNT 는 원, RATE 는 % 할인 */
export function benefitText(payload) {
  if (payload?.discountValue == null) return '확인 불가'
  return payload.discountType === 'RATE' ? `${Number(payload.discountValue)}% 할인` : `${money(payload.discountValue)} 할인`
}

const shortDate = (date) => {
  const [, m, d] = String(date).split('-').map(Number)
  return `${m}.${d}`
}

export function periodText(payload) {
  if (!payload?.validFrom || !payload?.validTo) return '확인 불가'
  return payload.validFrom === payload.validTo ? shortDate(payload.validFrom) : `${shortDate(payload.validFrom)}–${shortDate(payload.validTo)}`
}

/** 빈 목록은 매일 (계약). 월~금 · 토일은 묶어서 */
export function daysText(daysOfWeek) {
  if (!daysOfWeek?.length) return '매일'
  const days = DAY_ORDER.filter((day) => daysOfWeek.includes(day))
  if (days.length === 7) return '매일'
  if (days.length === 5 && WEEKDAYS.every((day) => days.includes(day))) return '평일'
  if (days.length === 2 && days.includes('SAT') && days.includes('SUN')) return '주말'
  return days.map((day) => DAY_LABEL[day]).join('·')
}

/** 빈 목록은 하루 종일 (계약) */
export function timeText(timeRanges) {
  if (!timeRanges?.length) return '하루 종일'
  return timeRanges.map((range) => `${range.start}–${range.end}`).join(', ')
}

export const scheduleText = (payload) => `${daysText(payload?.daysOfWeek)} ${timeText(payload?.timeRanges)}`

export function limitText(payload) {
  if (payload?.issueQty == null) return '확인 불가'
  return payload.usageLimitQty == null ? `${payload.issueQty}장` : `${payload.issueQty}장 · 사용 한도 ${payload.usageLimitQty}회`
}

/** 메뉴 이름은 메뉴 목록에서 찾는다. 목록에 없으면(삭제 등) 번호로 */
export function menuText(menuIds, menuNames = {}) {
  if (!menuIds?.length) return '확인 불가'
  return menuIds.map((id) => menuNames[id] ?? `메뉴 #${id}`).join(' · ')
}

// ---- 검증 결과 (evidence.validation) ----

export const calculatedOf = (suggestion) => suggestion?.evidence?.validation?.calculated ?? null

/** 메뉴별 마진율 중 가장 낮은 값 (모르는 메뉴가 있으면 그 사실을 같이) */
export function marginText(calculated) {
  const rates = (calculated?.menus ?? []).map((menu) => menu.marginRate)
  if (!rates.length) return '확인 불가'
  const known = rates.filter((rate) => rate != null).map(Number)
  if (!known.length) return '확인 불가'
  const text = `${Math.min(...known).toFixed(1)}%`
  return known.length < rates.length ? `${text} (일부 메뉴 원가 모름)` : known.length > 1 ? `최저 ${text}` : text
}

/**
 * 검증 결과(evidence.validation)의 남는 예산. budgetRemainingAfter 가 null 인 경우는 둘이다 (CouponSuggestService.validate):
 * BUDGET_UNKNOWN(예산은 있지만 기존 쿠폰의 할인 부담을 계산하지 못함) → 확인 불가, 그 밖(월 예산 없음)
 */
export function budgetAfterText(validation) {
  const value = validation?.calculated?.budgetRemainingAfter
  if (value == null) {
    if (!validation?.calculated) return '확인 불가'
    return (validation.issues ?? []).some((issue) => issue.code === 'BUDGET_UNKNOWN') ? '예산 확인 불가' : '월 예산 없음'
  }
  return Number(value) < 0 ? `${money(-Number(value))} 초과` : `${money(value)} 남음`
}

/** 보완 필요 사유 · 검증 문제 (evidence.issues 가 있으면 그것, 없으면 마지막 검증의 issues) */
export function issuesOf(suggestion) {
  const evidence = suggestion?.evidence ?? {}
  const issues = evidence.issues?.length ? evidence.issues : evidence.validation?.issues ?? []
  return issues.map((issue) => ({ code: issue.code, message: issue.message || '조건을 확인해 주세요.' }))
}

/** 사전 점검 보류는 조건 자체가 없다 (payload 비어 있음) */
export const isPrecheckHold = (suggestion) => suggestion?.status === 'NEEDS_FIX' && suggestion?.evidence?.stage === 'PRECHECK'

export const SETTINGS_ISSUES = ['NO_COUPON_SETTINGS', 'BUDGET_UNKNOWN', 'OVER_BUDGET']
