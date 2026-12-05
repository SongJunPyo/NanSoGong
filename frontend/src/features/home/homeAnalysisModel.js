import { suggestionStatusLabel } from '../../utils/suggestion.js'

/**
 * 홈 AI 운영 분석 화면 계산 (#368, 계약 contracts/home-analysis/README.md "화면 조회").
 * 결과 · 진행 · 실패 · 오래됨은 서버 값 그대로 쓰고 화면에서 상태나 숫자를 지어내지 않는다.
 */

export const HOME_ANALYSIS_JOB_FINISHED = ['SUCCEEDED', 'FAILED', 'CANCELED', 'SUPERSEDED']
export const HOME_PREVIEW_LIMIT = 3

/** 화면이 작업 하나를 지켜보는 최대 시간. 넘으면 조회를 멈추고 '다시 확인'을 보여 준다 (매출 AI 분석과 같은 값) */
export const HOME_ANALYSIS_JOB_WAIT_MS = 5 * 60 * 1000
export const HOME_ANALYSIS_PENDING_WAIT_MS = 60 * 1000

const isRunning = (job) => Boolean(job) && !HOME_ANALYSIS_JOB_FINISHED.includes(job.status)

/**
 * 화면이 지켜볼 작업 번호.
 * - 서버가 다른 진행 중 작업(runningJobId)을 주면 그 작업으로 바꾼다 (다른 탭 · 다른 기기에서 다시 분석한 경우)
 * - 지켜보던 작업이 끝나고 브리핑을 다시 읽었으면(settledJobId) 놓는다. 그 뒤 실패 표시는 서버 failedJob 만 쓴다
 *   (계약: 마지막 작업이 실패했고 그 뒤 결과가 없을 때만 온다) → 새 결과가 나오면 이전 실패 문구가 남지 않는다
 * - 다시 읽기에 실패해 브리핑에 끝난 작업이 진행 중으로 남아 있어도 다시 지켜보지 않는다
 */
export function nextWatchedJobId(watchedJobId, { runningJobId, settledJobId }) {
  if (runningJobId && runningJobId !== settledJobId) return runningJobId
  return watchedJobId && watchedJobId !== settledJobId ? watchedJobId : null
}

/**
 * 끝난 것을 아는 작업(settledJobId)이 브리핑에 아직 진행 중으로 보이는지.
 * 첫 브리핑을 읽는 중에 다시 읽기를 요청하면 TanStack Query 가 진행 중인 그 조회를 돌려줘 작업이 끝나기 전 값이 남을 수 있다 (PR #431 리뷰).
 * 이때는 그 진행 중 표시를 무시하고 브리핑을 한 번 더 읽는다
 */
export const staleRunningJob = (data, settledJobId) => Boolean(settledJobId) && data?.runningJob?.jobId === settledJobId

/**
 * 화면에 보일 상태 하나로 정리한다.
 * section = 홈 브리핑의 aiAnalysis ({ available, data, error }). job = 지켜보는 작업의 최신 조회 값.
 * - kind: 'loading' | 'error' (브리핑 · AI 칸 조회 실패. 둘 다 브리핑만 다시 읽을 수 있다: retryable) | 'empty' (결과 없음) | 'result'
 * - running: 진행 중 작업 / lost: 진행 상태를 확인하지 못한 문구 (조회 실패 · 기다린 시간 초과, 이때는 진행 중으로 보지 않는다)
 * - busy: 시작 요청 중(starting) · 진행 중 · 끝났지만 브리핑을 아직 다시 읽지 못함(settling). 이때는 결과 · 버튼 대신 진행 그림만 보인다
 *   (settling 을 빼면 끝난 순간 옛 브리핑으로 '결과 없음' · 분석 시작이 잠깐 보여 다시 분석이 한 번 더 돌 수 있다. PR #431 리뷰)
 * - failure: 시작 요청 실패 문구 또는 오늘 실패한 작업(failedJob) 문구. 새 결과가 없으면 이전 결과와 함께 보인다
 * - refresh: 버튼이 강제로 새 작업을 만들지(?refresh=true). 서버 값(결과 · failedJob)으로만 정한다.
 *   시작 요청 오류는 응답만 끊겼을 수도 있어 근거로 쓰지 않는다 (결과가 없으면 refresh=false 라 오늘 작업이 있으면 서버가 새로 만들지 않는다)
 */
export function homeAnalysisView({ section, pending, error, job, jobError, overdue, startError, starting = false, settling = false }) {
  if (pending) return { kind: 'loading' }
  if (error) return { kind: 'error', message: error.message, retryable: true }
  if (!section?.available) return { kind: 'error', message: section?.error?.message ?? 'AI 운영 분석을 불러오지 못했어요.', retryable: true }
  const data = section.data ?? {}
  const active = isRunning(job) ? job : !job && isRunning(data.runningJob) ? data.runningJob : null
  const lost = !active ? ''
    : overdue ? active.status === 'PENDING' ? '아직 분석이 시작되지 않았어요. 진행 상태를 다시 확인해 주세요.' : '분석이 예상보다 오래 걸려 진행 상태를 확인하지 못했어요.'
      : jobError ? jobError.message || '진행 상태를 확인하지 못했어요.' : ''
  const running = lost ? null : active
  const finishedJob = job && !isRunning(job) && job.status !== 'SUCCEEDED' ? job : null
  const failure = startError ? startError.message
    : running ? '' : data.failedJob ? jobFailureMessage(data.failedJob) : finishedJob ? jobFailureMessage(finishedJob) : ''
  const base = {
    running, lost, failure,
    busy: Boolean(starting || running || settling),
    refresh: Boolean(data.result || data.failedJob),
    stale: Boolean(data.result && data.stale), staleReason: data.result ? data.staleReason ?? null : null,
    businessDate: data.businessDate ?? null,
  }
  if (!data.result) return { ...base, kind: 'empty' }
  return { ...base, kind: 'result', result: data.result, finishedAt: data.resultFinishedAt ?? null }
}

/**
 * 분석 시작 · 다시 분석 버튼을 보여 줄지: 진행 중이 아니고 결과가 없거나 · 오래됐거나 · 실패했을 때.
 * 진행 상태를 놓쳤으면(lost) '다시 확인'만 둔다: 그 작업이 막 끝났다면 강제 다시 분석이 한 번 더 돌 수 있다 (PR #431 리뷰).
 * 서버에서 정말 멈춘 작업은 기한이 지나면 실패(TIMED_OUT)로 바뀌어 다시 확인 뒤 버튼이 나온다
 */
export function canRequestAnalysis(view) {
  if (view.kind !== 'result' && view.kind !== 'empty') return false
  if (view.busy || view.lost) return false
  return view.kind === 'empty' || view.stale || Boolean(view.failure)
}

/** 화면 읽기 프로그램에 알릴 짧은 문구 (분석 내용 전체를 다시 읽히지 않는다) */
export function analysisAnnouncement(view) {
  if (view.busy || view.kind === 'loading' || view.kind === 'error') return ''
  if (view.failure) return ''   // 실패 문구는 role="alert" 로 이미 알린다
  return view.kind === 'result' ? 'AI 운영 분석 결과를 보여 드려요.' : '아직 오늘의 AI 운영 분석 결과가 없어요.'
}

export function jobProgressLabel(job) {
  if (!job || job.status === 'PENDING') return 'AI 분석을 접수했어요 · 시작을 기다리고 있어요'
  return 'AI가 오늘 매출 · 재고 · 발주와 결정 대기 제안을 살펴보고 있어요'
}

const JOB_ERROR_MESSAGE = {
  AI_SERVICE_NOT_CONFIGURED: 'AI 서비스가 아직 연결되지 않았어요. 매장 현황은 그대로 확인할 수 있어요.',
  AI_SERVICE_UNAVAILABLE: 'AI 서비스에 연결하지 못했어요. 잠시 후 다시 분석해 주세요.',
  TIMED_OUT: 'AI 분석이 제한 시간 안에 끝나지 않았어요. 다시 분석해 주세요.',
  GENERATION_FAILED: 'AI가 분석 결과를 만들지 못했어요. 다시 분석해 주세요.',
  VALIDATION_FAILED: 'AI 분석 결과가 매장 자료와 맞지 않아 저장하지 않았어요. 다시 분석해 주세요.',
}

export function jobFailureMessage(job) {
  if (job?.status === 'CANCELED') return 'AI 분석이 취소됐어요.'
  if (job?.status === 'SUPERSEDED') return '더 새로운 분석 작업으로 바뀌었어요.'
  return JOB_ERROR_MESSAGE[job?.errorCode] ?? 'AI 분석을 끝내지 못했어요. 잠시 후 다시 분석해 주세요.'
}

/** 오래된 결과 안내. DATE_PASSED 는 결과 날짜를 함께 보여 준다 */
export function staleMessage(view) {
  if (!view.stale) return ''
  if (view.staleReason === 'DATE_PASSED') return `${view.result?.businessDate ?? '이전'} 분석이에요. 오늘 자료로 다시 분석해 보세요.`
  if (view.staleReason === 'DATA_CHANGED') return '분석 뒤 매출 · 재고 · 발주나 제안이 바뀌었어요. 다시 분석하면 지금 자료로 정리해요.'
  return '지금 자료와 다를 수 있는 분석이에요.'
}

export const TASK_TYPE_LABEL = {
  PURCHASE: '발주', COUPON: '쿠폰', MENU: '메뉴', RECEIVING: '입고 확인', INVENTORY: '재고 기록 확인', REVIEW: '자료 확인',
}
export const URGENCY_LABEL = { URGENT: '긴급', NORMAL: '보통' }
export const CONFLICT_KIND_LABEL = { STOCK_SHORTAGE: '재고 부족 재료 사용', DUPLICATE: '겹치는 제안' }
export const SUGGESTION_TYPE_LABEL = { PURCHASE: '발주', COUPON: '쿠폰', MENU: '메뉴' }

const MISSING_LABEL = {
  SALES_UNAVAILABLE: '매출을 읽지 못했어요',
  SALES_NOT_RECEIVED: '오늘 판매 자료를 아직 받지 못했어요',
  COMPARE_SALES_NOT_RECEIVED: '지난주 같은 요일 판매 자료가 없어요',
  INVENTORY_UNAVAILABLE: '재고를 읽지 못했어요',
  INVENTORY_NOT_INITIALIZED: '초기 재고가 없는 품목이 있어요',
  RECEIVING_UNAVAILABLE: '미입고 발주를 읽지 못했어요',
  WEATHER_UNAVAILABLE: '날씨를 읽지 못했어요',
  HOLIDAY_UNAVAILABLE: '공휴일을 읽지 못했어요',
}

/** 모르는 코드는 서버 코드를 그대로 보여 준다 (화면에서 뜻을 지어내지 않는다) */
export const missingLabel = (code) => MISSING_LABEL[code] ?? code
export const labelOf = (labels, code) => (code ? labels[code] ?? code : '')

/**
 * 제안 검토 화면 주소. 쿠폰은 추천 상세(주소의 id = 제안 번호), 메뉴는 추천 화면의 검토 창(`?suggestionId=`, 판매 분석과 같은 주소).
 * 발주 화면(`/orders/recommendation`)은 제안 번호를 받지 않아 첫 쪽으로 간다 (아직 목업 자료를 보여 준다. 매출 분석과 같은 주소).
 * 이동만 하고 승인 · 실행은 각 화면에서 사장님이 한다. 가리키는 제안이 없으면 null
 */
export function suggestionLink(type, suggestionId) {
  if (!suggestionId) return null
  if (type === 'COUPON') return `/promotions/${encodeURIComponent(suggestionId)}`
  if (type === 'PURCHASE') return '/orders/recommendation'
  if (type === 'MENU') return `/menu/recommendations?suggestionId=${encodeURIComponent(suggestionId)}`
  return null
}

/**
 * 제안 충돌은 제안 번호만 준다 (유형 없음). 받아 둔 결정 대기 제안 목록에서 유형을 찾는다.
 * 목록에 없으면(이미 결정됐거나 목록 밖) 유형을 모르므로 링크를 만들지 않는다
 */
export function suggestionTypes(...pages) {
  const types = new Map()
  for (const page of pages) for (const s of page?.content ?? []) types.set(s.suggestionId, s.suggestionType)
  return types
}

/** 가리키는 제안의 지금 상태 (분석 뒤 결정됐을 수 있다). 없으면 빈 글 */
export const statusText = (status) => suggestionStatusLabel(status)

/** 결과의 할 일: 서버가 URGENT 먼저 정렬해서 준다. 홈 카드에는 앞의 limit 개만 */
export const topTasks = (result, limit = HOME_PREVIEW_LIMIT) => (result?.tasks ?? []).slice(0, limit)

/** 분석을 기다리는 동안에도 서버에 저장된 실제 제안을 표시한다. 재고를 AI 제안으로 대신하지 않는다. */
export function homePreviewTasks(result, suggestions) {
  if (result?.tasks?.length) return topTasks(result)
  return (suggestions?.content ?? []).filter((suggestion) => ['PURCHASE', 'COUPON', 'MENU'].includes(suggestion.suggestionType)).slice(0, HOME_PREVIEW_LIMIT).map((suggestion) => ({
    type: suggestion.suggestionType, title: suggestion.title, urgency: suggestion.urgency,
    suggestionId: suggestion.suggestionId, suggestionStatus: suggestion.status,
  }))
}

/** SHORTAGE로 조회한 첫 두 이름과 서버 전체 건수만 사용한다. 초기 재고·실사 대상은 부족으로 세지 않는다. */
export function homeShortageSummary(page) {
  if (!page?.totalElements || !page.content?.length) return ''
  const names = page.content.slice(0, 2).map((item) => item.name).join(', ')
  const remaining = page.totalElements - Math.min(2, page.content.length)
  return `${names}${remaining > 0 ? ` 외 ${remaining}개` : ''} 부족`
}
