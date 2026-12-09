import { useLocation, useNavigate } from 'react-router-dom'
import { cameFromApp } from '@/utils/navigation'

/** 검토할 발주 제안 목록 = 발주 현황(26-0)의 [검토 대기] 탭 (예전 24 발주 제안 목록을 합쳤다) */
export const SUGGESTION_LIST = '/orders?tab=review'

/** 발주 현황 [검토 대기]에서 하위 화면으로 갈 때 넘기는 이동 상태 */
export const FROM_LIST = { fromList: true }

/** 발주 현황의 다른 탭에서 주문 대기(24-3)로 갈 때 넘기는 이동 상태: 뒤로 가기는 발주 현황, '목록으로 돌아가기'는 [검토 대기] */
export const FROM_ORDERS = { fromList: true, fromOrders: true }

/**
 * 발주 제안 하위 화면(24-1 상세 · 24-2 찾는 중 · 24-3 주문 대기)의 '목록으로 돌아가기'
 *   목록에서 왔으면(FROM_LIST) 기록을 한 칸 되돌린다. 목록 주소로 바꿔 넣으면 목록이 기록에 두 번 쌓여
 *   목록에서 뒤로 가기를 눌렀을 때 목록이 한 번 더 뜬다.
 *   발주 현황의 다른 탭에서 왔으면(FROM_ORDERS) 뒤로 가기는 발주 현황으로 가고, '목록으로 돌아가기'는 지금 화면을 [검토 대기]로 바꾼다
 *   다른 곳(품목 상세 · 알림 · 주소 직접 입력)에서 왔으면 '목록으로 돌아가기'는 지금 화면을 목록으로 바꾼다
 * @returns {{ fromList: boolean, state: object|null, backTo: number|(() => string|number), goList: () => void }}
 *   backTo: 헤더 ← 가 갈 곳. 목록 · 발주 현황에서 왔으면 -1 (온 화면으로 기록을 되돌린다).
 *     앱 안의 다른 화면(품목 상세 · 재고 · 알림 목록)에서 왔어도 -1 (온 화면으로). 앱 밖에서 바로 열었으면 목록 주소.
 *     앱 안에서 왔는지는 화면을 그린 뒤에 기록되므로 ← 를 누를 때 정한다 (함수)
 *   state: 다음 하위 화면으로 바꿔 넣을 때 그대로 넘긴다 (상세 → 주문 대기)
 */
export function useBackToList() {
  const location = useLocation()
  const navigate = useNavigate()
  const fromList = Boolean(location.state?.fromList)
  const fromOrders = Boolean(location.state?.fromOrders)
  return {
    fromList,
    state: fromList ? FROM_LIST : null,
    backTo: fromList ? -1 : () => (cameFromApp(location.key) ? -1 : SUGGESTION_LIST),
    goList: () => (fromList && !fromOrders ? navigate(-1) : navigate(SUGGESTION_LIST, { replace: true })),
  }
}
