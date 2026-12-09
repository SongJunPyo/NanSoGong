// 발주 제안 화면 계산 (#466, domain.md 발주 제안 · 발주 추천안 검토 · 승인). 금액은 서버 계산을 그대로 쓴다.

const toNumber = (value) => (value === null || value === undefined || value === '' ? null : Number(value))

/** 대안 사유 (payload candidates[].alternative.reason = 주 거래처 지정 상품을 확인한 결과) */
export const ALT_REASON_TEXT = {
  OUT_OF_STOCK: '지정 상품이 품절이라 찾은 대안이에요',
  PRODUCT_NOT_FOUND: '지정 상품을 찾지 못해 찾은 대안이에요',
  PRICE_LIMIT_EXCEEDED: '지정 상품이 가격 기준을 넘어 찾은 대안이에요',
  ARRIVAL_TOO_LATE: '지정 상품이 늦게 도착해 찾은 대안이에요',
  NO_DESIGNATED_PRODUCT: '지정 상품이 없어 찾은 상품이에요',
  OWNER_REQUESTED: '사장님이 요청해 찾은 대안이에요',
}

/** 수량 고치기 이유 (서버 PurchaseEditReason) */
export const EDIT_REASONS = [
  { value: 'STOCK_SITUATION', label: '재고 상황이 달라요' },
  { value: 'RECIPE_USAGE', label: '레시피 사용량이 달라요' },
  { value: 'SUPPLIER', label: '발주처 사정이에요' },
  { value: 'OTHER', label: '기타' },
]

/** 반려 이유 (18-1 반려 사유 화면과 같은 목록) */
export const REJECT_REASONS = ['지금은 필요 없어요', '금액이 부담돼요', '시기가 안 맞아요', '직접 처리할게요', '추천이 틀렸어요', '기타']

/**
 * 발주 신청 응답 (POST …/suggestion-jobs) 에서 그 품목의 다음 화면
 * @returns {{kind:'suggestion', suggestionId}|{kind:'job', jobId}|{kind:'skipped', reason, needReasons}|{kind:'unknown'}}
 */
export function startOutcome(response, itemId) {
  const id = Number(itemId)
  const started = response?.started?.find((row) => Number(row.itemId) === id)
  if (started?.suggestionId) return { kind: 'suggestion', suggestionId: started.suggestionId }
  if (started?.job?.jobId) return { kind: 'job', jobId: started.job.jobId }
  const skipped = response?.skipped?.find((row) => Number(row.itemId) === id)
  if (skipped) return { kind: 'skipped', reason: skipped.reason, needReasons: skipped.needReasons ?? [] }
  return { kind: 'unknown' }
}

/**
 * 열린 발주 추천(검토 대기 · 보류)을 품목 번호로 찾는 표 (#584: 재고 화면의 '추천 대기 중' · [추천 보기]).
 *   품목 하나에 열린 추천은 하나다 (같은 품목을 다시 신청하면 서버가 그 추천을 돌려준다). 겹치면 앞(최근) 것
 * @returns {Map<number, number>} itemId → suggestionId
 */
export function openSuggestionByItem(suggestions) {
  const map = new Map()
  for (const suggestion of suggestions ?? []) {
    const itemId = Number(suggestion?.payload?.itemId)
    if (Number.isInteger(itemId) && itemId > 0 && !map.has(itemId)) map.set(itemId, suggestion.suggestionId)
  }
  return map
}

/** 발주 신청을 건너뛴 사유 (PurchaseSuggestSkipReason + NO_NEED 면 발주 필요량 사유) */
export function skipText(reason, needReasons = []) {
  if (reason === 'NO_SUPPLIER') return '주요 거래처가 없어 후보를 찾을 수 없어요. 품목 수정에서 주요 거래처를 정해 주세요.'
  if (reason === 'MANUAL_SUPPLIER') return '단골 가게는 AI가 온라인으로 확인할 수 없어요. 가게에 직접 주문해 주세요.'
  if (needReasons.includes('COVERED_BY_INCOMING')) return '입고 예정으로 목표 수량이 채워져요. 지금은 더 주문하지 않아도 돼요.'
  if (needReasons.includes('NO_TARGET') || needReasons.includes('NOT_INITIALIZED')) return '목표 수량이 아직 정해지지 않아 주문할 양을 계산할 수 없어요.'
  if (needReasons.includes('NO_PACK_SIZE')) return '포장 규격이 없어 주문할 양을 계산할 수 없어요. 품목 수정에서 포장 규격을 넣어 주세요.'
  return '목표만큼 있어 지금은 주문할 양이 없어요.'
}

const JOB_ACTIVE = ['PENDING', 'RUNNING', 'WAITING_AUTH']

/**
 * AI 작업 진행 (GET …/agent/jobs/{id}) → running · done(suggestionId) · failed(errorCode)
 *   SUCCEEDED 는 제안을 저장했을 때만 온다. 후보가 없으면 FAILED · GENERATION_FAILED, 검증 실패는 VALIDATION_FAILED,
 *   조회가 멈추면 MALL_AUTH_REQUIRED(쇼핑몰 로그인 필요) · LOOKUP_FAILED(조회 오류) (contracts/purchase-suggest)
 *   성공인데 제안 번호가 없으면 화면이 멈추지 않게 실패로 본다
 */
export function jobView(job) {
  if (!job || JOB_ACTIVE.includes(job.status)) return { state: 'running' }
  if (job.status === 'SUCCEEDED' && job.suggestionId) return { state: 'done', suggestionId: job.suggestionId }
  return { state: 'failed', errorCode: job.errorCode ?? null }
}

/**
 * 작업 실패 문구 (실패 코드별) → { title, description, reconnect }
 *   상품 조회가 멈춘 실패는 원인을 나눈다: MALL_AUTH_REQUIRED 쇼핑몰 로그인 필요(reconnect = 쇼핑몰 다시 연결 버튼) · LOOKUP_FAILED 조회 오류.
 *   GENERATION_FAILED 는 살 수 있는 후보가 없음 (NO_PLAN)
 *   regenerated: 다시 추천받기 (원래 추천은 그대로 남는다)
 *   alternatives: 대안 추천 받기. 대안을 못 찾아도 주 거래처 추천(단골 가게 줄 · 지정 상품)은 그대로 남는다
 */
export function jobFailText(errorCode, { alternatives = false, regenerated = false } = {}) {
  const kept = alternatives ? '주 거래처 추천은 그대로 있어요. ' : regenerated ? '원래 추천은 그대로 있어요. ' : ''
  if (errorCode === 'MALL_AUTH_REQUIRED') {
    return { title: '쇼핑몰 로그인이 풀려서 멈췄어요', description: `${kept}쇼핑몰 연결 화면에서 [다시 연결]을 누른 뒤 다시 찾아 주세요.`, reconnect: true }
  }
  if (errorCode === 'LOOKUP_FAILED') {
    return { title: '쇼핑몰 상품을 불러오지 못해 멈췄어요', description: `${kept}잠시 뒤 다시 찾아 주세요. 계속 같으면 품목의 주로 사는 곳(쇼핑몰) 설정을 확인해 주세요.` }
  }
  // 다시 추천받기: 못 찾아도 원래 추천이 그대로 남는다 (도착 예정일이 지났으면 승인은 거절되니 잠시 뒤 다시 추천받는다)
  if (regenerated) {
    return {
      title: errorCode === 'GENERATION_FAILED' ? '새로 살 수 있는 후보를 찾지 못했어요' : '다시 찾다가 멈췄어요',
      description: '원래 추천은 그대로 있어요. 잠시 뒤 원래 추천에서 다시 추천받아 주세요.',
    }
  }
  if (alternatives) {
    return errorCode === 'GENERATION_FAILED'
      ? { title: '대신 살 다른 상품을 찾지 못했어요', description: '주 거래처 추천은 그대로 있어요. 주 거래처 추천으로 주문해 주세요.' }
      : { title: '대신 살 곳을 찾다가 멈췄어요', description: '주 거래처 추천은 그대로 있어요. 잠시 뒤 다시 찾아보거나 주 거래처 추천으로 주문해 주세요.' }
  }
  if (errorCode === 'GENERATION_FAILED') {
    return { title: '살 수 있는 후보를 찾지 못했어요', description: '품절이거나 조건에 맞는 상품이 없었어요. 잠시 뒤 품목 화면에서 다시 [발주 추천 받기]를 눌러 주세요.' }
  }
  if (errorCode === 'TIMED_OUT') return { title: '후보를 찾다가 멈췄어요', description: '시간이 너무 오래 걸렸어요. 다시 [발주 추천 받기]를 눌러 주세요.' }
  return { title: '후보를 찾다가 멈췄어요', description: '잠시 뒤 품목 화면에서 다시 [발주 추천 받기]를 눌러 주세요.' }
}

/**
 * 후보 한 줄을 카드 모양으로. 쇼핑몰 이름은 거래처(supplierId) 또는 제휴몰 목록(mallKey)에서 찾는다
 * @param names { suppliers: [{ id, name }], malls: [{ mallKey, mallName }] }
 */
export function candidateView(candidate, { suppliers = [], malls = [] } = {}) {
  const supplier = candidate.supplierId ? suppliers.find((row) => row.id === candidate.supplierId) : null
  const mall = candidate.mallKey ? malls.find((row) => row.mallKey === candidate.mallKey) : null
  const place = supplier?.name ?? mall?.mallName ?? (candidate.supplierId ? `거래처 ${candidate.supplierId}` : candidate.mallKey ?? '알 수 없는 곳')
  const manual = isManualCandidate(candidate)
  return {
    id: candidate.candidateId,
    manual, // 단골 가게 줄 (#423): 온라인으로 확인하지 않아 판매자 · 배송비가 없고, 산 적이 없으면 금액도 없다
    contact: manual ? supplier?.contact ?? null : null,
    supplierId: candidate.supplierId ?? null, // 등록한 거래처 후보만. 그 거래처의 주문 대기를 찾는다 (queuedCompanions)
    place,
    partner: !candidate.supplierId && Boolean(candidate.mallKey), // 아직 거래처로 등록하지 않은 제휴 쇼핑몰 → 승인하면 거래처가 생긴다
    productName: candidate.productName,
    sellerName: candidate.sellerName ?? null,
    qty: Number(candidate.qty),
    unitPrice: toNumber(candidate.unitPrice),
    shippingFee: manual ? null : toNumber(candidate.shippingFee) ?? 0,
    line: toNumber(candidate.lineAmount),
    total: toNumber(candidate.totalAmount),
    expectedArrival: candidate.expectedArrival ?? null,
    altReason: candidate.alternative?.reason ? ALT_REASON_TEXT[candidate.alternative.reason] ?? '지정 상품 대신 찾은 대안이에요' : null,
  }
}

/**
 * 수량 고치기 본문의 candidates. 고친 값이 없는 후보는 원래 수량. 바뀐 것이 없으면 null
 * @param qtyById { candidateId: number | '' }
 */
export function editLines(candidates, qtyById) {
  let changed = false
  const lines = candidates.map((candidate) => {
    const edited = qtyById[candidate.candidateId]
    const qty = edited === undefined ? Number(candidate.qty) : edited
    if (qty === '' || !Number.isInteger(qty) || qty < 1) throw new Error('수량은 1 이상 정수로 입력해 주세요')
    if (qty !== Number(candidate.qty)) changed = true
    return { candidateId: candidate.candidateId, qty }
  })
  return changed ? lines : null
}

/**
 * [대안 추천 받기]를 보일 제안: 결정 전(검토 대기 · 보류) 주 거래처 추천(단골 가게 줄 또는 쓸 수 있는 지정 상품)이고 아직 대안이 없다
 *   찾은 뒤의 새 버전(주 거래처 줄 + 대안)과 자동 대안 제안(품절 · 가격 초과 · 도착 늦음 · 지정 안 함)에서는 보이지 않는다
 */
export function canSearchAlternatives(suggestion) {
  if (!['PENDING', 'ON_HOLD'].includes(suggestion?.status)) return false
  const payload = suggestion.payload
  const candidates = payload?.candidates ?? []
  return ['MANUAL_SUPPLIER', 'OK'].includes(payload?.designated?.outcome)
    && candidates.length > 0 && candidates.every((candidate) => candidate.alternative == null)
}

const dayText = (date) => {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date ?? '')
  return match ? `${Number(match[2])}월 ${Number(match[3])}일` : null
}

const AUTO_ALTERNATIVE_TEXT = {
  OUT_OF_STOCK: ({ named }) => `${named('이(가)', '이')} 지금 품절이에요. 그래서 AI가 다른 상품을 대안으로 찾았어요.`,
  PRODUCT_NOT_FOUND: () => '설정한 상품을 쇼핑몰에서 찾을 수 없어요(판매 종료 등). 그래서 AI가 다른 상품을 대안으로 찾았어요. 품목 수정에서 상품을 다시 골라 주세요.',
  PRICE_LIMIT_EXCEEDED: ({ named, check }) => {
    const price = toNumber(check?.price)
    return `${named('이(가)', '이')} ${price === null ? '지금' : `지금 ${won0(price)}원으로`} 가격 기준을 넘었어요. 그래서 AI가 다른 상품을 대안으로 찾았어요.`
  },
  ARRIVAL_TOO_LATE: ({ named, check }) => {
    const day = dayText(check?.expectedArrival)
    return `${named('은(는)', '은')} ${day ? `${day}에 와서 ` : ''}필요한 날보다 늦어요. 그래서 AI가 다른 상품을 대안으로 찾았어요.`
  },
  // 후보는 주 거래처가 아닌 쇼핑몰일 수 있어 쇼핑몰 이름을 쓰지 않는다
  NO_DESIGNATED_PRODUCT: () => '설정한 상품이 없어 AI가 찾은 상품이에요.',
}

/**
 * 자동 대안 제안 안내: 설정한 상품에 무슨 일이 있었는지 + 그래서 AI가 대안을 찾았다는 것 (그래서 [대안 추천 받기]가 없다)
 *   사유는 designated.outcome, 상품 이름 · 가격 · 도착일은 서버 조회 기록 evidence.designatedCheck (없으면 '설정한 상품')
 * @returns {{ text: string } | null}
 */
export function autoAlternativeNotice(suggestion) {
  const designated = suggestion?.payload?.designated
  const build = AUTO_ALTERNATIVE_TEXT[designated?.outcome]
  const hasAlternative = (suggestion?.payload?.candidates ?? []).some((candidate) => candidate.alternative != null)
  if (!build || !hasAlternative) return null
  const check = suggestion.evidence?.designatedCheck ?? null
  // 상품 이름을 알면 "설정한 상품 '…'이(가)", 모르면 "설정한 상품이"
  const named = (josa, plain) => (check?.productName ? `설정한 상품 '${check.productName}'${josa}` : `설정한 상품${plain}`)
  const text = build({ named, check })
  return { text: `${text} 이미 대안을 찾아 드려서 [대안 추천 받기]는 보이지 않아요.` }
}

/** 단골 가게 주문 결과를 기다리는 시간 (#423 · UF-13). 넘으면 화면에 '결과 미입력'을 띄운다 (알림 발송은 범위 밖) */
export const MANUAL_RESULT_WAIT_MS = 24 * 60 * 60 * 1000

/** 단골 가게 주문 대기가 만들어진 지(createdAt) 24시간이 지났는데 결과를 입력하지 않았는가 */
export function manualResultOverdue(queue, now = Date.now()) {
  if (queue?.orderMethod !== 'MANUAL') return false
  const created = Date.parse(queue.createdAt ?? '')
  return Number.isFinite(created) && now - created >= MANUAL_RESULT_WAIT_MS
}

/**
 * 주문 대기 목록 요약: 거래처 수 · 품목 줄 수 · 금액 상한 합 · 금액을 모르는 대기 수 · 결과 미입력 단골 가게 수
 *   단가를 모르는 단골 가게 대기(#423)는 maxTotalAmount 가 null → 0원으로 세지 않고 확인된 금액(pricedAmount)만 더하고 unpriced 로 센다
 *   overdue: 만든 지 24시간이 지나도 결과를 입력하지 않은 단골 가게 대기 (manualResultOverdue)
 */
export function queueSummary(queues = [], now = Date.now()) {
  return queues.reduce(
    (sum, queue) => {
      const max = toNumber(queue.maxTotalAmount)
      return {
        malls: sum.malls + 1,
        lines: sum.lines + (queue.lines?.length ?? 0),
        total: sum.total + (max ?? toNumber(queue.pricedAmount) ?? 0),
        unpriced: sum.unpriced + (max === null ? 1 : 0),
        overdue: sum.overdue + (manualResultOverdue(queue, now) ? 1 : 0),
      }
    },
    { malls: 0, lines: 0, total: 0, unpriced: 0, overdue: 0 },
  )
}

/**
 * [바로 주문하기]로 함께 주문되는 품목: 고른 후보 거래처의 쇼핑몰 주문 대기에 이미 모인 품목 이름 (겹치는 이름은 하나로)
 *   주문서는 주문 대기 하나 = 주문서 하나라서, 바로 주문해도 먼저 담아 둔 품목이 같이 주문된다
 *   단골 가게 후보 · 아직 거래처가 아닌 새 쇼핑몰 후보(supplierId 없음)는 쇼핑몰 주문 대기가 없어 빈 목록
 *   이 제안의 품목 줄은 뺀다: 승인 직후 주문 대기를 다시 읽으면 방금 담은 줄이 보이기 때문
 * @param exclude 뺄 품목 번호 하나 또는 여러 개(배열 · Set). 묶음은 묶음의 모든 품목을 뺀다
 */
export function queuedCompanions(queues, view, exclude = null) {
  if (!view || view.manual || !view.supplierId) return []
  const skip = new Set(exclude === null || exclude === undefined ? [] : typeof exclude === 'object' ? [...exclude].map(Number) : [Number(exclude)])
  const queue = (queues ?? []).find((row) => row.supplierId === view.supplierId && row.orderMethod === 'BROWSER')
  const others = (queue?.lines ?? []).filter((line) => !skip.has(Number(line.itemId)))
  return [...new Set(others.map((line) => line.itemName ?? line.productName).filter(Boolean))]
}

// ---- 묶음 승인 (AI 발주 추천에서 여러 품목을 골라 [주문하기]) ----

export const BATCH_PATH = '/orders/recommendation/batch'

/**
 * 묶음 주소: 품목마다 '품목번호:j작업번호'(AI 가 찾는 중) 또는 '품목번호:s제안번호'(바로 만든 제안). 새로고침해도 같은 묶음을 본다
 * @param started [{ itemId, next: startOutcome 결과 }] — 시작한(suggestion · job) 품목만
 */
export function batchPath(started) {
  const parts = started.map(({ itemId, next }) => `${Number(itemId)}:${next.kind === 'job' ? `j${next.jobId}` : `s${next.suggestionId}`}`)
  return `${BATCH_PATH}?items=${parts.join(',')}`
}

/** 묶음 주소의 items → [{ itemId, jobId, suggestionId }]. 모양이 틀린 칸 · 겹친 품목은 뺀다 */
export function parseBatch(items) {
  const seen = new Set()
  const entries = []
  for (const part of String(items ?? '').split(',')) {
    const match = /^(\d+):([js])(\d+)$/.exec(part.trim())
    if (!match || seen.has(Number(match[1]))) continue
    seen.add(Number(match[1]))
    entries.push({ itemId: Number(match[1]), jobId: match[2] === 'j' ? Number(match[3]) : null, suggestionId: match[2] === 's' ? Number(match[3]) : null })
  }
  return entries
}

/**
 * 묶음 품목 하나의 지금 상태 → { state, suggestion, errorCode, status }
 *   ready: 결정 전(검토 대기 · 보류) 제안이 있다. 품목으로 찾으므로 수량을 고쳐 생긴 새 버전도 같은 품목이다
 *   searching: AI 가 찾는 중이거나, 만든 제안을 아직 읽는 중
 *   failed: AI 가 찾지 못했거나 작업을 읽지 못했다 (errorCode)
 *   closed: 그 제안이 이미 끝났다 (status = 승인 · 반려 · 만료 등. 상세에서 따로 승인한 경우)
 *   대안 탐색(발주 수정의 [대안 추천 받기], alt = { job: { data, isError }, suggestionId: 시작한 제안 }):
 *     찾는 중이면 searching(alternatives) — 대안이 오기 전의 옛 제안으로 승인되지 않게 주문을 막는다
 *     못 찾았으면 원래 제안이 그대로라 ready 에 altFailed(errorCode) 를 붙인다. 지금 제안이 그 작업을 시작한 제안일 때만
 *     (다른 제안이면 예전에 같은 품목으로 찾은 기록이라 무시한다). 찾았으면 새 버전(같은 품목)이 ready 다
 * @param open 결정 전 발주 제안 목록 · job { data, isError } · fetched 만든 제안을 번호로 읽은 것 { data, isError } · alt 대안 탐색
 */
export function batchRow(entry, { open = [], job = null, fetched = null, alt = null } = {}) {
  if (alt) {
    const view = alt.job?.isError ? { state: 'failed', errorCode: null } : jobView(alt.job?.data)
    if (view.state === 'running') return { state: 'searching', alternatives: true }
    const row = baseBatchRow(entry, { open, job, fetched })
    const same = row.state === 'ready' && row.suggestion?.suggestionId === alt.suggestionId
    return view.state === 'failed' && same ? { ...row, altFailed: view.errorCode ?? null } : row
  }
  return baseBatchRow(entry, { open, job, fetched })
}

function baseBatchRow(entry, { open, job, fetched }) {
  const live = open.find((suggestion) => Number(suggestion?.payload?.itemId) === entry.itemId)
  if (live) return { state: 'ready', suggestion: live }
  let suggestionId = entry.suggestionId
  if (entry.jobId) {
    if (job?.isError) return { state: 'failed', errorCode: null }
    const view = jobView(job?.data)
    if (view.state === 'running') return { state: 'searching' }
    if (view.state === 'failed') return { state: 'failed', errorCode: view.errorCode }
    suggestionId = view.suggestionId
  }
  if (!suggestionId || fetched?.isError) return { state: 'failed', errorCode: null }
  const suggestion = fetched?.data
  if (!suggestion) return { state: 'searching' }
  if (['PENDING', 'ON_HOLD'].includes(suggestion.status)) return { state: 'ready', suggestion }
  return { state: 'closed', status: suggestion.status }
}

/** 묶음에서 이미 끝난 품목 문구 */
export function batchClosedText(status) {
  if (status === 'APPROVED') return '이미 승인했어요. 같은 곳 주문서에 함께 담겨요'
  if (status === 'REJECTED') return '반려한 제안이에요'
  if (status === 'EXPIRED') return '부족이 풀려 끝난 제안이에요'
  return '이미 끝난 제안이에요'
}

// 발주 수정(24-7)에서 정한 것은 서버에 저장하는 결정이 아니라 브라우저 탭(sessionStorage)에 둔다
//   고른 후보: { 제안 번호: 후보 번호 } · 대안 탐색 작업: { 품목 번호: 작업 번호 } (돌아온 한 번에 주문하기가 읽는다)
export const BATCH_PICKS_KEY = 'nansogong:purchase-batch-picks'
export const BATCH_ALT_JOBS_KEY = 'nansogong:purchase-batch-alt-jobs'

/** 탭 저장소의 표 하나. 없거나 깨졌으면 빈 표 */
function readSessionMap(storage, key) {
  try {
    const map = JSON.parse(storage?.getItem(key) ?? '{}')
    return map && typeof map === 'object' && !Array.isArray(map) ? map : {}
  } catch {
    return {}
  }
}

/** 표에 한 칸을 남긴다. 저장소를 못 쓰면(개인 정보 보호 모드 등) 남기지 못해도 화면은 그대로 쓴다 */
function saveSessionMap(storage, key, id, value) {
  const map = { ...readSessionMap(storage, key), [String(id)]: value }
  try {
    storage?.setItem(key, JSON.stringify(map))
  } catch {
    // 남기지 못하면 고른 후보는 추천 후보로, 대안 탐색은 끝난 뒤 새 버전으로 보인다
  }
  return map
}

/** 고른 후보 표 { 제안 번호: 후보 번호 } */
export const readBatchPicks = (storage) => readSessionMap(storage, BATCH_PICKS_KEY)
/** 고른 후보를 남긴다. 남기지 못하면 추천 후보로 승인된다 */
export const saveBatchPick = (storage, suggestionId, candidateId) => saveSessionMap(storage, BATCH_PICKS_KEY, suggestionId, candidateId)

/**
 * 대안 탐색 작업 표 { 품목 번호: { jobId, suggestionId } }. suggestionId = 대안 탐색을 시작한 제안
 *   모양이 다른 칸(예전 형식 · 깨진 값)은 뺀다
 */
export function readBatchAltJobs(storage) {
  const map = readSessionMap(storage, BATCH_ALT_JOBS_KEY)
  return Object.fromEntries(Object.entries(map).filter(([, value]) => Number(value?.jobId) > 0 && Number(value?.suggestionId) > 0)
    .map(([itemId, value]) => [itemId, { jobId: Number(value.jobId), suggestionId: Number(value.suggestionId) }]))
}
/** 대안 탐색을 시작한 품목의 작업 번호 · 시작한 제안 번호를 남긴다 (한 번에 주문하기가 그 품목을 찾는 중으로 보고 주문을 막는다) */
export const saveBatchAltJob = (storage, itemId, jobId, suggestionId) =>
  saveSessionMap(storage, BATCH_ALT_JOBS_KEY, itemId, { jobId: Number(jobId), suggestionId: Number(suggestionId) })

/** 주문을 마친(승인한) 품목의 고른 후보 · 대안 탐색 작업을 지운다. 같은 탭에서 나중에 같은 품목으로 묶음을 만들 때 섞이지 않게 */
export function forgetBatchItems(storage, { itemIds = [], suggestionIds = [] }) {
  const drop = (key, ids) => {
    const map = readSessionMap(storage, key)
    for (const id of ids) delete map[String(id)]
    try {
      storage?.setItem(key, JSON.stringify(map))
    } catch {
      // 지우지 못해도 다음 묶음은 제안 번호로 걸러진다 (batchRow 의 alt.suggestionId · pickedCandidate)
    }
  }
  drop(BATCH_PICKS_KEY, suggestionIds)
  drop(BATCH_ALT_JOBS_KEY, itemIds)
}

/**
 * [N개 승인하고 주문서 만들기] 결과 안내 (승인 일부 실패 · 주문서 실패를 함께 알린다)
 * @param notMade 만들지 못한 주문서 [{ supplierName, code, message }]
 * @returns {{ text, tone, action: 'mall' | 'queue' | null }} action: 안내에 붙일 이동 (쇼핑몰 연결 화면 · 주문 대기)
 */
export function batchResultNotice({ approvedCount = 0, failedCount = 0, madeCount = 0, notMade = [] }) {
  const parts = []
  if (failedCount > 0) parts.push(`${failedCount}개는 승인하지 못했어요. 품목 아래 이유를 확인해 주세요.`)
  if (approvedCount > 0) parts.push(`${approvedCount}개는 승인했어요.`)
  if (madeCount > 0) parts.push(`주문서 ${madeCount}개를 만들고 있어요.`)
  const auth = notMade.filter((row) => row.code === 'MALL_AUTH_REQUIRED')
  const other = notMade.filter((row) => row.code !== 'MALL_AUTH_REQUIRED')
  if (auth.length > 0) {
    parts.push(`${auth.map((row) => row.supplierName ?? '쇼핑몰').join(' · ')} 연결이 필요해 주문서를 만들지 못했어요. 승인한 품목은 주문 대기에 있어요.`)
  }
  if (other.length > 0) {
    parts.push(`주문서 ${other.length}개를 만들지 못했어요${other[0].message ? ` (${other[0].message})` : ''}. 주문 대기에서 [주문서 만들기]를 다시 눌러 주세요.`)
  }
  const bad = failedCount > 0 || notMade.length > 0
  return { text: parts.join(' '), tone: bad ? 'error' : 'info', action: auth.length > 0 ? 'mall' : other.length > 0 ? 'queue' : null }
}

/** 묶음에서 승인할 후보: 고른 후보가 그 제안에 있으면 그것, 아니면 추천(첫) 후보. 수량을 고쳐 새 버전이 되면 번호가 바뀔 수 있다 */
export function pickedCandidate(suggestion, picks = {}) {
  const candidates = suggestion?.payload?.candidates ?? []
  const picked = picks[String(suggestion?.suggestionId)]
  return candidates.find((candidate) => candidate.candidateId === picked) ?? candidates[0] ?? null
}

/** 묶음 품목의 체크: 사장님이 누른 값이 있으면 그것, 없으면 보류한 제안만 빼고 체크 */
export function batchChecked(row, toggled) {
  const itemId = row.entry.itemId
  if (toggled.has(itemId)) return toggled.get(itemId)
  return row.suggestion?.status !== 'ON_HOLD'
}

/**
 * 체크한 품목(고른 후보, 없으면 추천 후보)을 주문서 단위로 묶어 미리 보여 줄 것
 *   주문서는 쇼핑몰마다 하나: 등록한 거래처는 supplierId, 새 쇼핑몰 후보는 mallKey 로 나눈다
 * @returns {{ groups: [{ key, place, manual, items: string[], companions: string[] }], total, unpriced }}
 *   total: 후보 총액 합 (배송비는 후보마다 따로 산 값이라 실제는 같거나 적다) · unpriced: 금액을 모르는 품목 수
 */
export function batchPlan(suggestions, names = {}, queues = [], picks = {}) {
  const groups = new Map()
  const itemIds = suggestions.map((row) => Number(row.payload?.itemId))
  let total = 0
  let unpriced = 0
  for (const suggestion of suggestions) {
    const candidate = pickedCandidate(suggestion, picks)
    if (!candidate) continue
    const view = candidateView(candidate, names)
    const amount = view.total
    if (amount === null) unpriced += 1
    else total += amount
    const key = view.supplierId ? `s${view.supplierId}` : `m${candidate.mallKey}`
    if (!groups.has(key)) groups.set(key, { key, place: view.place, manual: view.manual, items: [], companions: queuedCompanions(queues, view, itemIds) })
    groups.get(key).items.push(batchItemName(suggestion))
  }
  return { groups: [...groups.values()], total, unpriced }
}

/** 제안의 품목 이름: 단골 가게 줄은 상품 이름(= 품목 이름), 쇼핑몰 추천은 제목("{품목} 발주")에서 */
export function batchItemName(suggestion) {
  const candidates = suggestion?.payload?.candidates ?? []
  const manual = candidates.find(isManualCandidate)
  return manual?.productName ?? suggestion?.title?.replace(/ 발주$/, '') ?? '품목'
}

/**
 * 발주 현황(26-0)을 주소에 ?tab= 없이 열었을 때 처음 열 탭. 결정 전 제안 조회 { isSuccess, isError, data } 로 정한다
 *   검토할 제안이 있으면 'review', 없거나 못 읽었으면 'progress', 아직 받는 중이면 null (정하지 않는다 → 화면은 불러오는 중)
 */
export function firstOrderTab(suggestions) {
  if (suggestions?.isSuccess) return suggestions.data?.length ? 'review' : 'progress'
  if (suggestions?.isError) return 'progress'
  return null
}

/** 도착 예정일 '2026-12-05' → '12월 5일 도착 예정'. 없으면 '도착일 미정' */
export function arrivalText(date) {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date ?? '')
  return match ? `${Number(match[2])}월 ${Number(match[3])}일 도착 예정` : '도착일 미정'
}

/**
 * 발주 상세의 주문서 상태(checkout.state) → 사장님 문구 (#408). checkout 이 없으면 null
 *   CREATING · AWAITING_PAYMENT · CHECKING_PAYMENT · PAID · FAILED(서버 안내 message)
 */
export function checkoutStateText(checkout) {
  if (!checkout) return null
  switch (checkout.state) {
    case 'CREATING':
      return '주문서를 만들고 있어요'
    case 'AWAITING_PAYMENT':
      return '결제만 남았어요'
    case 'CHECKING_PAYMENT':
      return '결제를 확인하고 있어요'
    case 'PAID':
      return '결제 완료'
    default:
      return checkout.message || '주문서를 만들지 못했어요'
  }
}

// ---- 발주 현황 (26-0): 서버 발주 목록 한 줄 → 카드 ----

/**
 * 발주 현황이 읽는 상태. 진행 중 · 확인 필요(ACTIVE)는 끝나지 않은 발주라 모두 읽고, 계속 쌓이는 완료(DONE)는 서버에서 페이지로 나눠 읽는다.
 *   READY_TO_SEND 중 쇼핑몰 · 단골 가게 주문 대기는 주문 대기 화면(24-3)이 맡아 빼고, 보내는 중인 API 거래처 발주만 남긴다 (isListedOrder)
 */
export const ACTIVE_ORDER_STATUSES = ['READY_TO_SEND', 'REQUESTED', 'ACCEPTED', 'SHIPPING', 'PARTIALLY_RECEIVED', 'NEEDS_CHECK']
export const DONE_ORDER_STATUSES = ['RECEIVED', 'CLOSED', 'CANCELED']

/** 발주 현황에 보일 발주인지: 주문 대기(쇼핑몰 · 단골 가게의 READY_TO_SEND)만 뺀다 */
export const isListedOrder = (order) => order.status !== 'READY_TO_SEND' || order.orderMethod === 'API'

// group: 탭 — progress(진행 중) | done(완료) | issue(실패·확인 필요)
const ORDER_STATE = {
  READY_TO_SEND: { group: 'progress', status: '보내는 중', tone: 'blue' },
  REQUESTED: { group: 'progress', status: '주문 완료', tone: 'blue' },
  ACCEPTED: { group: 'progress', status: '접수됨', tone: 'blue' },
  SHIPPING: { group: 'progress', status: '배송 중', tone: 'blue' },
  PARTIALLY_RECEIVED: { group: 'progress', status: '부분 입고', tone: 'amber' },
  NEEDS_CHECK: { group: 'issue', status: '확인 필요', tone: 'warn' },
  RECEIVED: { group: 'done', status: '입고 완료', tone: 'ok' },
  CLOSED: { group: 'done', status: '정리됨', tone: 'gray' },
  CANCELED: { group: 'done', status: '취소됨', tone: 'gray' },
}
// 결제 전 쇼핑몰 발주의 주문서 상태 (checkoutState). 결제 화면(24-4)으로 연결한다
const CHECKOUT_STATE = {
  CREATING: { group: 'progress', status: '주문서 만드는 중', tone: 'blue' },
  AWAITING_PAYMENT: { group: 'progress', status: '결제 대기', tone: 'amber' },
  CHECKING_PAYMENT: { group: 'progress', status: '결제 확인 중', tone: 'blue' },
}
const SEND_FAILED = { group: 'issue', status: '전송 실패', tone: 'warn' }
const PAYMENT_FAILED = { group: 'issue', status: '결제 실패', tone: 'warn' }

const seoulDate = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' })
/** '2026-12-08T03:43:00Z' → '12.8' (서울 날짜) */
const monthDay = (instant) => {
  const [, month, day] = seoulDate.format(new Date(instant)).split('-')
  return `${Number(month)}.${Number(day)}`
}

/**
 * 발주 목록 한 줄(PurchaseOrderSummaryResponse) → { id, group, title, status, tone, sub, to }
 *   결제 전 쇼핑몰 발주(BROWSER · REQUESTED · PENDING)는 주문서 상태로 만드는 중 · 결제 대기 · 결제 확인 중을 나누고 결제 화면에 연결한다.
 *   보내기 전 API 거래처 발주(READY_TO_SEND)는 보내기 실행이 실패(sendStatus FAILED)했으면 '전송 실패', 아니면 '보내는 중'.
 *   결제 실패 · 결과 확인 필요는 '실패·확인 필요' 탭. 그 밖의 카드는 발주 상세(26)로 연결한다 (입고 확인은 거기서)
 */
export function orderView(order) {
  const base = ORDER_STATE[order.status] ?? { group: 'issue', status: '확인 필요', tone: 'warn' }
  const browser = order.orderMethod === 'BROWSER'
  const checkout = browser && order.status === 'REQUESTED' && order.paymentStatus === 'PENDING' ? CHECKOUT_STATE[order.checkoutState] : null
  const paymentFailed = order.paymentStatus === 'FAILED' && base.group !== 'done'
  const sendFailed = order.status === 'READY_TO_SEND' && order.sendStatus === 'FAILED'
  const state = paymentFailed ? PAYMENT_FAILED : sendFailed ? SEND_FAILED : checkout ?? base
  const amount = toNumber(order.totalAmount)
  const placed = order.orderedAt ?? order.createdAt
  const sub = [
    placed ? `${monthDay(placed)} 주문` : null,
    amount === null ? null : `${won0(amount)}원`,
    state.group === 'progress' ? arrivalText(order.expectedArrival) : null,
  ].filter(Boolean).join(' · ')
  return {
    id: order.id,
    ...state,
    title: `${order.supplierName ?? '거래처'} 발주`,
    sub,
    to: checkout || (browser && paymentFailed) ? `/orders/checkout?order=${order.id}` : `/orders/${order.id}`,
  }
}

// ---- 입고 확인 (UF-14): 발주 상세(26) [입고 확인] → 입고 확인(27) ----

/** 더 받을 수량이 남은 줄 (다 받은 줄 · 정리한 줄 · 거절된 줄은 서버가 remainingQty 0) */
export const receivableLines = (order) => (order?.lines ?? []).filter((line) => Number(line.remainingQty) > 0)

const RECEIVABLE = ['REQUESTED', 'ACCEPTED', 'SHIPPING', 'PARTIALLY_RECEIVED']

/** 주문이 들어간 발주 (보내기 전 · 결과 확인 필요 · 끝난 발주 제외). 쇼핑몰 주문은 결제 확인(PAID) 뒤에만 (주문서만 만든 발주는 아직 주문 전) */
const isPlaced = (order) => RECEIVABLE.includes(order?.status) && (order.orderMethod !== 'BROWSER' || order.paymentStatus === 'PAID')

/** 입고 확인을 열 수 있는 발주: 주문이 들어갔고 받을 줄이 남음 */
export const canReceive = (order) => isPlaced(order) && receivableLines(order).length > 0

// ---- 안 온 수량 정리 · 발주 취소 (#244): 발주 상세(26) ----

/** 안 온 수량 정리 이유 (기타는 직접 입력) */
export const CLOSE_REASONS = ['품절', '거래처 사정', '다른 곳에서 샀음', '기타']

/** 안 온 수량을 정리할 수 있는 줄: 주문이 들어간 발주의 아직 다 받지 않은 줄 (결과 확인 필요 발주는 서버 409 — 실제로 오고 있을 수 있다) */
export const canCloseLine = (order, line) => isPlaced(order) && ['ORDERED', 'ACCEPTED', 'PARTIALLY_RECEIVED'].includes(line?.lineStatus)

/**
 * 발주를 취소할 수 있는지: 직접 주문(단골 가게 · MANUAL) 또는 보내기 전 발주이고, 아무것도 안 왔고, 끝나지 않음.
 * 이미 보낸 쇼핑몰 주문은 서버 400 (쇼핑몰에서 취소한 뒤 안 온 수량을 정리한다)
 */
export const canCancel = (order) =>
  ['READY_TO_SEND', ...RECEIVABLE].includes(order?.status)
  && (order.orderMethod === 'MANUAL' || order.status === 'READY_TO_SEND')
  && (order.lines ?? []).every((line) => Number(line.arrivedQty) === 0)

// ---- 단골 가게 발주 (#423): 승인 → 연락 시트(전화 · 문자) → 주문 결과 입력 ----

/** 단골 가게 줄인지: 상품 코드가 없는 후보 (Spring 이 AI 없이 만든 제안, designated.outcome = MANUAL_SUPPLIER) */
export function isManualCandidate(candidate) {
  return Boolean(candidate) && !candidate.productRef
}

/** 단골 가게 승인 버튼 문구. 예상 금액이 있으면 붙인다 */
export function manualApproveText(view) {
  return view.total === null ? `승인하고 ${view.place}에 연락하기` : `승인하고 ${view.place}에 연락하기 · 예상 ${won0(view.total)}원`
}

const won0 = (value) => Math.round(Number(value)).toLocaleString('ko-KR')

/**
 * 연락 · 결과 입력에 쓰는 줄 (끝난 줄 제외). 발주 상세(승인 응답 purchaseOrder) · 주문 대기 조회 둘 다 받는다
 * @returns [{ lineId, itemName, qty, purchaseUnit, unitPrice }]
 */
export function manualLines(source) {
  const lines = source?.lines ?? []
  return lines
    .filter((line) => !['RECEIVED', 'REJECTED', 'CLOSED_REMAINING'].includes(line.lineStatus))
    .map((line) => ({
      lineId: line.lineId ?? line.id,
      itemName: line.itemName ?? line.productName,
      qty: Number(line.qty ?? line.quantity),
      purchaseUnit: line.purchaseUnit || '개',
      unitPrice: toNumber(line.unitPrice),
    }))
}

/** 문자 본문: 모인 품목 · 수량 (매장 이름 · 금액은 넣지 않는다. 예상 금액은 실제 가격과 헷갈릴 수 있다) */
export function manualSmsText(lines) {
  return ['안녕하세요. 주문 부탁드립니다.', ...lines.map((line) => `- ${line.itemName} ${line.qty.toLocaleString('ko-KR')}${line.purchaseUnit}`)].join('\n')
}

/** 문자 앱 주소 (본문을 미리 채운다). 번호의 숫자만 쓴다 */
export function smsHref(phone, body) {
  return `sms:${phone.trim().startsWith('+') ? '+' : ''}${phone.replace(/\D/g, '')}?&body=${encodeURIComponent(body)}`
}

/**
 * 주문 결과 입력 본문 (POST …/manual-result). 남은 줄을 모두 보낸다 (주문 안 함 = 수량 0)
 * @param inputs { [lineId]: { qty: number|'', unitPrice: number|'' } } — 고치지 않은 줄은 승인 수량 · 예상 단가
 * @param shippingFee number|'' (비우면 없음)
 * @throws Error 화면에 보여 줄 문구 (수량 · 단가 · 배송비가 틀렸거나 모두 0)
 */
export function manualResultBody(lines, inputs, shippingFee) {
  const items = lines.map((line) => {
    const input = inputs[line.lineId] ?? {}
    const qty = input.qty === undefined ? line.qty : input.qty
    const unitPrice = input.unitPrice === undefined ? line.unitPrice ?? '' : input.unitPrice
    if (qty === '' || !Number.isInteger(qty) || qty < 0) throw new Error(`${line.itemName} 수량은 0 이상 정수로 입력해 주세요`)
    if (qty > 0 && (unitPrice === '' || unitPrice === null || !(Number(unitPrice) >= 0))) throw new Error(`${line.itemName} 단가를 입력해 주세요`)
    return { purchaseOrderItemId: line.lineId, qty, unitPrice: qty > 0 ? Number(unitPrice) : null }
  })
  if (items.every((item) => item.qty === 0)) throw new Error('주문한 품목이 없어요. 주문하지 않았으면 닫고 주문 대기에서 품목을 빼 주세요')
  if (shippingFee !== '' && shippingFee !== null && !(Number(shippingFee) >= 0)) throw new Error('배송비는 0 이상으로 입력해 주세요')
  return { items, shippingFee: shippingFee === '' || shippingFee === null ? null : Number(shippingFee) }
}

/** 입력한 결과의 합계 (화면 미리보기. 실제 금액은 서버가 다시 계산한다). 계산할 수 없으면 null */
export function manualResultTotal(lines, inputs, shippingFee) {
  try {
    const body = manualResultBody(lines, inputs, shippingFee)
    return body.items.reduce((sum, item) => sum + item.qty * (item.unitPrice ?? 0), 0) + (body.shippingFee ?? 0)
  } catch {
    return null
  }
}
