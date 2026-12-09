import { formatCashflowSyncedAt } from '../../utils/format.js'
import { salesComparisonRange } from './salesModel.js'
import { isSetSuggestion } from '../../utils/suggestion.js'
import { AGENT_JOB_FINISHED } from '../../utils/agentJob.js'

/**
 * 매출 AI 원인 분석 · 운영 제안 화면 계산 (#215, 계약 contracts/sales-analysis/README.md).
 * 결과 · 상태는 서버 값 그대로 쓰고 화면에서 진행이나 숫자를 지어내지 않는다.
 */

export const ANALYSIS_JOB_FINISHED = AGENT_JOB_FINISHED

/** 화면이 작업을 지켜보는 최대 시간. 넘으면 조회를 멈추고 '다시 확인'을 보여 준다 (서버가 작업을 끝내지 않는 경우 대비) */
export const ANALYSIS_JOB_WAIT_MS = 5 * 60 * 1000
export const ANALYSIS_PENDING_WAIT_MS = 60 * 1000

const DAY_MS = 24 * 60 * 60 * 1000
const yesterdayOf = (today) => new Date(Date.parse(`${today}T00:00:00Z`) - DAY_MS).toISOString().slice(0, 10)

/** AI 분석 기본 기간: 어제가 든 달의 1일 ~ 어제 (매월 1일이면 지난달 전체). today 는 한국 날짜 'YYYY-MM-DD' */
export function analysisDefaultRange(today) {
  const yesterday = yesterdayOf(today)
  return { from: `${yesterday.slice(0, 7)}-01`, to: yesterday }
}

/**
 * 분석은 어제까지만 한다 (서버도 오늘이 든 기간은 400). 오늘은 판매가 아직 다 들어오지 않아 매출이 줄어든 것처럼 보인다.
 * 고른 기간이 오늘에 걸치면 끝을 어제로 자른다. 기간이 통째로 오늘 이후면 null (분석할 수 없음)
 */
export function endedRange(range, today) {
  const yesterday = yesterdayOf(today)
  if (range.from > yesterday) return null
  return { from: range.from, to: range.to > yesterday ? yesterday : range.to }
}

/**
 * 분석 기간 + 비교 기간 (어제까지로 자른 뒤). 매출 보기와 같은 규칙이다: 이번 달(1일 ~ 어제)이면 지난달 같은 날까지,
 * 그 밖은 바로 앞 같은 길이. 분석할 수 없으면 null
 */
export function analysisPeriod(range, today) {
  const ended = endedRange(range, today)
  if (!ended) return null
  const { from: monthStart, to: yesterday } = analysisDefaultRange(today)
  const preset = ended.to === yesterday && ended.from === monthStart ? 'month' : 'custom'
  const compare = salesComparisonRange(ended, preset)
  return { ...ended, compareFrom: compare.from, compareTo: compare.to }
}

/**
 * 이미 비교 기간이 정해진 기간(매출 탭 요약 카드)을 어제까지로 자른다. 자르지 않아도 되면 그대로,
 * 잘랐으면 비교 기간을 바로 앞 같은 길이로 다시 잡는다. 분석할 수 없으면 null
 */
export function endedPeriod(period, today) {
  const ended = endedRange(period, today)
  if (!ended) return null
  if (ended.to === period.to) return period
  const compare = salesComparisonRange(ended, 'custom')
  return { ...ended, compareFrom: compare.from, compareTo: compare.to }
}

/**
 * 화면에 보일 상태 하나로 정리한다.
 * - result: 저장된 결과 (진행 중이어도 · 새 분석이 실패해도 이전 결과를 계속 보여 준다)
 * - running: 진행 중 작업 (이 화면에서 시작했거나, 다시 들어왔을 때 서버가 준 runningJob)
 * - failure: 이 화면에서 지켜본 작업이 성공 없이 끝났을 때의 문구
 * - lost: 진행 중인 작업의 상태를 확인하지 못했을 때의 문구 (작업 조회 실패 · 기다린 시간 초과). 이때는 진행 중으로 보지 않는다
 * kind: 'loading' | 'error' | 'empty' | 'result'
 */
export function analysisView({ data, isLoading, error, job, startError, jobError, overdue }) {
  const active = isRunning(job) || (!job && isRunning(data?.runningJob)) ? (job ?? data.runningJob) : null
  const lost = !active ? ''
    : overdue ? active.status === 'PENDING' ? '아직 분석이 시작되지 않았어요. 진행 상태를 다시 확인해 주세요.' : '분석이 예상보다 오래 걸려 진행 상태를 확인하지 못했어요.'
      : jobError ? '진행 상태를 확인하지 못했어요.' : ''
  const running = lost ? null : active
  const failure = startError ? startError.message
    : job && ANALYSIS_JOB_FINISHED.includes(job.status) && job.status !== 'SUCCEEDED' ? jobFailureMessage(job) : ''
  const base = { running, lost, failure, stale: Boolean(data?.result && data.stale) }
  if (isLoading) return { ...base, kind: 'loading' }
  if (error) return { ...base, kind: 'error', message: error.message }
  if (!data?.result) return { ...base, kind: 'empty' }
  return { ...base, kind: 'result', result: data.result, finishedAt: data.resultFinishedAt }
}

/** AI 도우미 알림 주소의 aiSheet → 팝업에서 열 장. 운영 제안(actions)만 둘째 장이다 */
export const sheetRequestPage = (aiSheet) => (aiSheet === 'actions' ? 1 : 0)

/**
 * 운영 제안 장에서 운영 제안을 새로 요청하는가. 둘째 장이 열려 있고 지금 진단에 맞는 운영 제안이 아직 없을 때 한 번만.
 * 결과 · 진행 중 · 실패 · 상태 확인 못 함 · 결과 조회 중이거나 이미 요청했으면 하지 않는다
 */
export function shouldStartActions({ open, page, current, view, fetching, busy, awaiting, requested }) {
  return Boolean(open && page === 1 && current && view.kind === 'empty' && !fetching && !busy && !view.failure && !view.lost && !awaiting && !requested)
}

const isRunning = (job) => Boolean(job) && !ANALYSIS_JOB_FINISHED.includes(job.status)

/** 진행 표시. 단계 이름은 Python 그래프(#297)가 정하기 전이라 상태만 보여 준다 */
export function jobProgressLabel(job) {
  if (!job || job.status === 'PENDING') return 'AI 분석을 접수했어요 · 시작을 기다리고 있어요'
  return 'AI가 매출 · 비용 자료를 분석하고 있어요'
}

const JOB_ERROR_MESSAGE = {
  TIMED_OUT: 'AI 분석이 제한 시간 안에 끝나지 않았어요. 다시 분석해 주세요.',
  GENERATION_FAILED: 'AI가 분석 결과를 만들지 못했어요. 다시 분석해 주세요.',
  VALIDATION_FAILED: 'AI 분석 결과가 서버 자료와 맞지 않아 저장하지 않았어요. 다시 분석해 주세요.',
  INSUFFICIENT_DATA: '분석할 매출 · 비용 자료가 부족해요. 자료를 확인한 뒤 다시 분석해 주세요.',
}

export function jobFailureMessage(job) {
  if (job?.status === 'CANCELED') return 'AI 분석이 취소됐어요.'
  if (job?.status === 'SUPERSEDED') return '더 새로운 분석 작업으로 바뀌었어요.'
  return JOB_ERROR_MESSAGE[job?.errorCode] ?? 'AI 분석을 끝내지 못했어요. 잠시 후 다시 분석해 주세요.'
}

/** 결과의 자료 기준 시각 ('자료 12.1 09:00 기준') · 분석이 끝난 시각 ('12.1 09:05 분석') */
export const formatAnalysisAsOf = (dataAsOf) => (dataAsOf ? `자료 ${formatCashflowSyncedAt(dataAsOf)}` : '자료 기준 시각 확인 불가')
export const formatAnalysisFinishedAt = (finishedAt) => formatCashflowSyncedAt(finishedAt).replace(/ 기준$/, ' 분석')

export const CAUSE_KIND = {
  OBSERVED: { label: '확인된 변화', tone: 'tint' },
  POSSIBLE: { label: '함께 나타난 요인 · 원인으로 단정하지 않아요', tone: 'line' },
}
export const causeKind = (kind) => CAUSE_KIND[kind] ?? CAUSE_KIND.POSSIBLE

export function analysisIntro(mode) {
  if (mode === 'TODAY') return '어제까지 최근 7일치를 묶어 분석해 드릴게요.'
  if (mode === 'DAY') return '일주일 전 같은 요일과 비교해 분석해 드릴게요.'
  return '바로 직전 같은 기간과 비교해 분석해 드릴게요.'
}


const ACTION_TYPE_LABEL = { PURCHASE: '발주', COUPON: '쿠폰', MENU: '메뉴', REVIEW: '자료 확인' }
export const actionTypeLabel = (type) => ACTION_TYPE_LABEL[type] ?? '운영 제안'

/** 현재 보고서의 표시 필터다. 서버의 생성 기준·알림 수신 설정을 바꾸지 않는다. */
export const ANALYSIS_ACTION_CATEGORIES = [
  { value: 'ALL', label: '전체' },
  ...Object.entries(ACTION_TYPE_LABEL).map(([value, label]) => ({ value, label })),
]

export function filterAnalysisActions(actions, category = 'ALL') {
  return actions.filter((action) => !isSetSuggestion({ suggestionType: action.type, title: `${action.title ?? ''} ${action.reason ?? ''}` })
    && (category === 'ALL' || action.type === category))
}

export { suggestionStatusLabel } from '../../utils/suggestion.js'

/**
 * 운영 제안 → 검토 화면. 기존 제안을 가리키면 그 제안으로, 아니면 그 기능의 목록으로 보낸다 (분석은 제안을 새로 만들지 않는다).
 * 자료 확인(REVIEW)은 이동 없이 안내만 한다
 */
export function actionLink({ type, suggestionId }) {
  if (type === 'COUPON') return suggestionId ? { to: `/promotions/${suggestionId}`, label: '이 쿠폰 검토하기' } : { to: '/promotions', label: '쿠폰 추천 보기' }
  if (type === 'PURCHASE') return suggestionId ? { to: `/orders/recommendation/${encodeURIComponent(suggestionId)}`, label: '이 발주 추천 검토하기' } : { to: '/orders/recommendation', label: '발주 추천 보기' }
  if (type === 'MENU') return { to: suggestionId ? `/menu/recommendations?suggestionId=${encodeURIComponent(suggestionId)}` : '/menu/recommendations', label: suggestionId ? '이 메뉴 추천 검토하기' : '메뉴 추천 보기' }
  return null
}

const MISSING_LABEL = {
  SALES_NOT_RECEIVED: '분석 기간에 판매 자료를 받지 못한 날이 있어요',
  MATERIAL_COST_UNCONFIRMED: '분석 기간에 원가를 알 수 없는 판매가 있어요',
  EXPENSE_UNCONFIRMED: '분석 기간에 확인하지 않은 비용이 있어요',
  COMPARE_SALES_NOT_RECEIVED: '비교 기간에 판매 자료를 받지 못한 날이 있어요',
  COMPARE_MATERIAL_COST_UNCONFIRMED: '비교 기간에 원가를 알 수 없는 판매가 있어요',
  COMPARE_EXPENSE_UNCONFIRMED: '비교 기간에 확인하지 않은 비용이 있어요',
}
/** 부족한 자료 코드 → 문구. 모르는 코드는 하나로 묶어 알린다 (지우지 않는다) */
export function missingLabels(codes = []) {
  const known = codes.filter((code) => MISSING_LABEL[code]).map((code) => MISSING_LABEL[code])
  return codes.some((code) => !MISSING_LABEL[code]) ? [...known, '그 밖에 부족한 자료가 있어요'] : known
}
