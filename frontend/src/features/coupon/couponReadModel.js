import { formatCashflowAmount } from '../../utils/format.js'

export const COUPON_PERIOD_STATUSES = { RUNNING: '진행 중', ENDED: '기간 종료', UPCOMING: '운영 예정', STOPPED: '취소됨', REPLACED: '수정 전 버전' }
export const COUPON_POS_STATUSES = { PENDING: 'POS 반영 대기', SYNCED: 'POS 반영 완료', FAILED: 'POS 반영 실패', CHECKING: 'POS 결과 확인 중', UNSUPPORTED: 'POS 등록 미지원' }
export const COUPON_USAGE_STATUSES = { NO_RECORDS: '수신 기록 없음', RECORDED_ONLY: '수신 기록 한정', PARTIAL: '일부 지표 확인 불가', INCONSISTENT: '기록 확인 필요' }
export const COUPON_EVENT_TYPES = { USE: '사용', CANCEL: '사용 취소', REFUND: '환불' }

const REASONS = {
  COLLECTION_RANGE_UNKNOWN: '전체 사용 기록을 받은 기간은 아직 확인되지 않았어요.',
  CANCEL_REFUND_NOT_COLLECTED: '취소·환불 기록은 아직 자동으로 받지 못해요.',
  REAL_POS_NOT_VERIFIED: '실제 POS에서 전체 수집이 정상 동작하는지는 검증 전이에요.',
  EVENT_SOURCE_UNVERIFIED: '출처를 확인하지 못한 기록이 포함돼 있어요.',
  DEMO_DATA: '시연용으로 저장한 기록이 포함돼 있어요.',
  POS_NOT_CONNECTED: 'POS 연결 상태를 확인해 주세요.',
  PLUGIN_KEY_NOT_ISSUED: 'POS 플러그인 키를 발급하고 POS에 등록해 주세요.',
  COLLECTION_STATUS_UNAVAILABLE: '수신 상태를 조회하지 못했어요. 아래 성과 수치는 계속 확인할 수 있어요.',
  COLLECTION_NOT_CONNECTED: '쿠폰 사용 내역 자동 수집이 연결되지 않았어요.',
  PROVENANCE_UNVERIFIED: '실제 POS 기록인지 데모 기록인지 확인되지 않았어요.',
  ISSUED_COUNT_UNKNOWN: '실제 발행량을 알 수 없어 사용률·전환율을 계산할 수 없어요.',
  NO_RECEIVED_RECORDS: '이 기간에 받은 기록이 없어요. 실제 사용이 0건이라는 뜻은 아니에요.',
  POS_SYNC_NOT_CONFIRMED: 'POS 등록 완료를 확인하지 못했어요.',
  MULTIPLE_USES_PER_ORDER_UNCONFIRMED: '같은 주문의 여러 사용 기록을 확인해야 해요.',
  CONFLICTING_DUPLICATE_USE: '같은 주문의 사용 금액이 서로 달라요.',
  REFUND_SEMANTICS_UNCONFIRMED: '부분 환불 후 사용 건수·적용 매출을 아직 확정할 수 없어요.',
  ORDER_AMOUNT_MISSING: '연결된 주문 금액이 없어 적용 매출을 확인할 수 없어요.',
  EVENT_SOURCE_MISMATCH: '다른 쿠폰이나 연동의 기록이 섞여 있어요.',
  ORDER_LINK_MISSING: '주문이 연결되지 않은 사용 기록이 있어요.',
  INVALID_USE_RECORD: '사용 기록의 금액이나 원본 연결을 확인해야 해요.',
  ORIGINAL_USE_MISSING: '취소·환불의 원래 사용 기록을 찾지 못했어요.',
  REVERSAL_ORDER_MISMATCH: '취소·환불과 원래 사용의 주문이 달라요.',
  CANCEL_SEMANTICS_UNCONFIRMED: '취소 금액이나 환불 중복 여부를 확인해야 해요.',
  INVALID_REFUND_SIGN: '환불 할인액의 부호를 확인해야 해요.',
  REVERSAL_EXCEEDS_USE: '취소·환불 할인액이 원래 할인액보다 커요.',
  OBSERVATION_NOT_CAUSAL: '운영 전후 관측 비교이며 쿠폰만으로 생긴 효과는 아니에요.',
  STORE_SALES_NOT_TARGET_MENU_ONLY: '대상 메뉴만이 아니라 매장 전체 매출·주문을 비교해요.',
  ALL_HOURS_NOT_COUPON_TIME_ONLY: '쿠폰 시간대만이 아니라 영업일 전체를 비교해요.',
  TODAY_AND_FUTURE_EXCLUDED: '진행 중인 오늘과 미래 날짜는 전후 비교에서 제외했어요.',
  NON_ADJACENT_BASELINE: '비교 기간 사이에 간격이 있어요. 운영 전은 쿠폰 시작 직전 기간이에요.',
  NO_OPERATING_DAYS_IN_RANGE: '선택한 기간에 비교할 수 있는 지난 운영일이 없어요.',
  COMPARISON_DATE_OUT_OF_RANGE: '운영 전 비교 기간이 조회 가능한 날짜 범위를 벗어나요.',
  SALES_NOT_FULLY_RECEIVED: '전·중 기간의 매출을 모두 받지 못해 증감을 비교할 수 없어요.',
  PERIOD_IN_PROGRESS: '비교 기간이 아직 진행 중이에요.',
}

export const couponReasonMessages = (codes = []) => [...new Set(codes.map((code) => REASONS[code] ?? '추가 확인이 필요한 자료가 있어요.'))]
const known = (value) => value != null && Number.isFinite(Number(value))
export const formatCouponCount = (value, signed = false) => known(value) ? `${signed && Number(value) > 0 ? '+' : ''}${Number(value).toLocaleString('ko-KR')}건` : '확인 불가'
export const formatCouponRate = (value, signed = false) => known(value) ? `${signed && Number(value) > 0 ? '+' : ''}${Number(value).toLocaleString('ko-KR', { maximumFractionDigits: 2 })}%` : '확인 불가'

/** 수신 상태는 collection만 사용한다. 옛 usage의 고정 상태·출처로 덮지 않는다. */
export function couponCollectionView(collection) {
  const unavailable = !collection || collection.status === 'UNAVAILABLE'
  const statuses = { NOT_RECEIVED: '아직 받은 사용 기록이 없어요', PARTIAL: '일부 사용 기록을 받았어요', UNAVAILABLE: '사용 기록 수신 상태를 확인하지 못했어요' }
  const sources = { NONE: '수신 기록 없음', DEMO: '시연 기록', PLUGIN_REPORTED: 'POS 플러그인이 보낸 기록', MIXED: '여러 출처가 섞인 기록', UNVERIFIED: '출처 미확인 기록' }
  return {
    title: unavailable ? statuses.UNAVAILABLE : statuses[collection.status] ?? '사용 기록 수신 상태 확인 필요',
    source: unavailable ? '출처 확인 불가' : sources[collection.provenance] ?? '출처 확인 필요',
    pluginUses: unavailable ? null : collection.recordedPluginUses,
    otherEvents: unavailable ? null : collection.otherRecordedEvents,
    lastReceivedAt: unavailable ? null : collection.lastReceivedAt,
    realPosVerified: !unavailable && collection.realPosVerified === true,
    reasons: couponReasonMessages(unavailable ? ['COLLECTION_STATUS_UNAVAILABLE'] : collection.missingReasons),
  }
}

export function couponUsageReasons(usage, collection) {
  const superseded = collection ? ['COLLECTION_NOT_CONNECTED', 'PROVENANCE_UNVERIFIED'] : []
  return couponReasonMessages((usage.missingReasons ?? []).filter((code) => !superseded.includes(code)))
}

/** 조회 결과가 줄어 현재 페이지가 없어지면 남은 마지막 페이지로 옮긴다. */
export function couponPageAfterShrink(page, totalPages) {
  if (!Number.isInteger(totalPages) || totalPages < 0) return null
  const last = Math.max(0, totalPages - 1)
  return page > last ? last : null
}

/** null과 실제 0을 구분하고, 발행 계획·사용 한도로 비율을 만들지 않는다. */
export function couponUsageMetrics(usage = {}) {
  if (usage.status === 'NO_RECORDS') usage = { ...usage, useCount: null, discountAmount: null, appliedSales: null, issuedCount: null, usageRate: null, conversionRate: null }
  return [
    ['사용 건수', formatCouponCount(usage.useCount)],
    ['누적 할인액', formatCashflowAmount(usage.discountAmount)],
    ['적용 매출', formatCashflowAmount(usage.appliedSales)],
    ['사용률', formatCouponRate(usage.usageRate)],
    ['실제 발행량', known(usage.issuedCount) ? `${Number(usage.issuedCount).toLocaleString('ko-KR')}장` : '확인 불가'],
    ['전환율', formatCouponRate(usage.conversionRate)],
  ]
}

/** 증감은 서버가 비교 가능하다고 한 경우에만 그대로 표시한다. 화면에서 다시 계산하지 않는다. */
export function couponComparisonMetrics(comparison = {}) {
  return [
    { label: '매출', before: formatCashflowAmount(comparison.before?.salesAmount), during: formatCashflowAmount(comparison.during?.salesAmount),
      change: formatCashflowAmount(comparison.comparable ? comparison.salesChange?.amount : null, true), rate: formatCouponRate(comparison.comparable ? comparison.salesChange?.rate : null, true) },
    { label: '주문', before: formatCouponCount(comparison.before?.orderCount), during: formatCouponCount(comparison.during?.orderCount),
      change: formatCouponCount(comparison.comparable ? comparison.orderChange?.amount : null, true), rate: formatCouponRate(comparison.comparable ? comparison.orderChange?.rate : null, true) },
  ]
}
