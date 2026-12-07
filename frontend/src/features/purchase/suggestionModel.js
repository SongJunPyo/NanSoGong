// 발주 제안 화면 계산 (#466, domain.md 발주 제안 · 발주 추천안 검토 · 승인). 금액은 서버 계산을 그대로 쓴다.

const toNumber = (value) => (value === null || value === undefined || value === '' ? null : Number(value))

/** 대안 사유 (payload candidates[].alternative.reason = 주 거래처 지정 상품을 확인한 결과) */
export const ALT_REASON_TEXT = {
  OUT_OF_STOCK: '지정 상품이 품절이라 찾은 대안이에요',
  PRODUCT_NOT_FOUND: '지정 상품을 찾지 못해 찾은 대안이에요',
  PRICE_LIMIT_EXCEEDED: '지정 상품이 가격 기준을 넘어 찾은 대안이에요',
  ARRIVAL_TOO_LATE: '지정 상품이 늦게 도착해 찾은 대안이에요',
  NO_DESIGNATED_PRODUCT: '지정 상품이 없어 찾은 상품이에요',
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
 *   SUCCEEDED 는 제안을 저장했을 때만 온다. 후보가 없으면 FAILED · GENERATION_FAILED, 검증 실패는 VALIDATION_FAILED (contracts/purchase-suggest)
 *   성공인데 제안 번호가 없으면 화면이 멈추지 않게 실패로 본다
 */
export function jobView(job) {
  if (!job || JOB_ACTIVE.includes(job.status)) return { state: 'running' }
  if (job.status === 'SUCCEEDED' && job.suggestionId) return { state: 'done', suggestionId: job.suggestionId }
  return { state: 'failed', errorCode: job.errorCode ?? null }
}

/** 작업 실패 문구 (실패 코드별) */
export function jobFailText(errorCode) {
  if (errorCode === 'GENERATION_FAILED') {
    return { title: '살 수 있는 후보를 찾지 못했어요', description: '품절이거나 쇼핑몰 조회가 멈췄어요. 잠시 뒤 재고 화면에서 다시 발주 신청해 주세요.' }
  }
  if (errorCode === 'TIMED_OUT') return { title: '후보를 찾다가 멈췄어요', description: '시간이 너무 오래 걸렸어요. 다시 발주 신청해 주세요.' }
  return { title: '후보를 찾다가 멈췄어요', description: '잠시 뒤 재고 화면에서 다시 발주 신청해 주세요.' }
}

/**
 * 후보 한 줄을 카드 모양으로. 쇼핑몰 이름은 거래처(supplierId) 또는 제휴몰 목록(mallKey)에서 찾는다
 * @param names { suppliers: [{ id, name }], malls: [{ mallKey, mallName }] }
 */
export function candidateView(candidate, { suppliers = [], malls = [] } = {}) {
  const supplier = candidate.supplierId ? suppliers.find((row) => row.id === candidate.supplierId) : null
  const mall = candidate.mallKey ? malls.find((row) => row.mallKey === candidate.mallKey) : null
  const place = supplier?.name ?? mall?.mallName ?? (candidate.supplierId ? `거래처 ${candidate.supplierId}` : candidate.mallKey ?? '알 수 없는 곳')
  return {
    id: candidate.candidateId,
    place,
    partner: !candidate.supplierId && Boolean(candidate.mallKey), // 아직 거래처로 등록하지 않은 제휴 쇼핑몰 → 승인하면 거래처가 생긴다
    productName: candidate.productName,
    sellerName: candidate.sellerName ?? null,
    qty: Number(candidate.qty),
    unitPrice: toNumber(candidate.unitPrice),
    shippingFee: toNumber(candidate.shippingFee) ?? 0,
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

/** 주문 대기 목록 요약: 쇼핑몰 수 · 품목 줄 수 · 금액 상한 합 */
export function queueSummary(queues = []) {
  return queues.reduce(
    (sum, queue) => ({ malls: sum.malls + 1, lines: sum.lines + (queue.lines?.length ?? 0), total: sum.total + (toNumber(queue.maxTotalAmount) ?? 0) }),
    { malls: 0, lines: 0, total: 0 },
  )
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
