/** 매장 API 주소 `/stores/{storeId}`. 매장을 고르기 전이면 서버에 보내지 않고 바로 알린다 */
export function storePath(storeId) {
  if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
  return `/stores/${encodeURIComponent(storeId)}`
}
