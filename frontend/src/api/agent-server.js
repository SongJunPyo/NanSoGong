import { storePath } from './store-path.js'

/**
 * 공통 AI 작업 · 제안 조회 HTTP 계약 (domain.md AI 작업 · 제안 조회). 쿠폰 · 메뉴 · 발주 · 매출 · 홈 · 알림 API 가 이것으로 주소를 만든다.
 * missing: 번호가 비었을 때 서버에 보내지 않고 알릴 문구. 없으면 검사하지 않는다.
 * 제안 목록의 거르는 조건(query)은 기능마다 달라 부르는 쪽이 만든다.
 */
export function createAgentApi(request) {
  const agent = (storeId) => `${storePath(storeId)}/agent`
  const id = (value, missing) => {
    if (missing && (value == null || value === '')) throw new Error(missing)
    return encodeURIComponent(value)
  }
  return {
    getJob: (storeId, jobId, { signal, missing } = {}) => request(`${agent(storeId)}/jobs/${id(jobId, missing)}`, { signal }),
    getSuggestion: (storeId, suggestionId, { signal, missing } = {}) =>
      request(`${agent(storeId)}/suggestions/${id(suggestionId, missing)}`, { signal }),
    getSuggestions: (storeId, query, { signal } = {}) => request(`${agent(storeId)}/suggestions?${query}`, { signal }),
  }
}
