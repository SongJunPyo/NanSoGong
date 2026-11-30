// AI 발주 추천의 품목별 승인 상태 — 홈 할 일 · 추천 화면이 같은 기준을 쓴다
//   추천(rec): { items: [{ id, ... }], approvedIds: [품목 id] }

/** 아직 승인하지 않은 추천 품목 */
export const pendingRecItems = (rec) => rec.items.filter((it) => !rec.approvedIds.includes(it.id))

/** 추천 화면 주소의 ?items= 품목 id 목록 (없으면 null) */
export const recPathItems = (to) => {
  const query = to.split('#')[0].split('?')[1] ?? ''
  const ids = new URLSearchParams(query).get('items')?.split(',').filter(Boolean)
  return ids?.length ? ids : null
}

/**
 * 이 추천 화면 주소가 가리키는 품목을 모두 승인했나 → 홈의 할 일 · 확인 대기에서 뺄지 정한다
 *   ?items=milk 면 우유만 본다 (원두만 승인했으면 우유 카드는 그대로). 품목 지정이 없으면 추천 전체
 *   추천에 없는 품목만 가리키면 승인할 게 없으므로 '아님'
 */
export const isRecPathDone = (to, rec) => {
  const asked = recPathItems(to)
  const target = asked ? asked.filter((id) => rec.items.some((it) => it.id === id)) : rec.items.map((it) => it.id)
  return target.length > 0 && target.every((id) => rec.approvedIds.includes(id))
}
