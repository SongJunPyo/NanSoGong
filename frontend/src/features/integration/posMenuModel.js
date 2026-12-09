/** POS 메뉴 연결 화면 계산 (#155). 화면 · 쿼리 코드와 떼어 단위 테스트한다 */

/**
 * 목록이 줄어 지금 페이지가 없어졌으면 옮길 페이지. 그대로면 null.
 * 예) 미연결 51개 중 2페이지의 마지막 항목을 처리 → 1페이지로
 */
export function pageAfterShrink(page, totalPages) {
  if (totalPages == null || page < totalPages) return null
  return Math.max(0, totalPages - 1)
}

/** 이전 조회 결과를 잠깐 보여 줘도 되는지: 같은 POS 계정 안에서 상태 · 페이지만 바뀔 때만 (계정이 바뀌면 숨긴다) */
export const sameIntegration = (previousIntegrationId, integrationId) => previousIntegrationId != null && previousIntegrationId === integrationId

/**
 * 직접 고르기 목록. 기본 메뉴 행은 앱 기본 메뉴, 옵션 행은 판매 중지가 아닌 앱 옵션.
 * 메뉴를 불러오는 중 · 실패면 빈 목록이 아니라 그 상태를 돌려준다 (실제 빈 목록과 구분한다)
 */
export function mappingChoices(row, menusQuery) {
  if (menusQuery.error) return { state: 'error', message: menusQuery.error.message, choices: [] }
  if (!menusQuery.data) return { state: 'loading', choices: [] }
  const menus = menusQuery.data.filter((menu) => !menu.deletedAt)
  const choices = row.posOptionCode !== ''
    ? menus.flatMap((menu) => (menu.options ?? []).filter((option) => option.saleStatus !== 'INACTIVE').map((option) => ({ id: option.id, label: menu.name + ' · ' + option.name })))
    : menus.map((menu) => ({ id: menu.id, label: menu.name }))
  return { state: choices.length ? 'ready' : 'empty', choices }
}

/**
 * 설정 목록 "POS 서비스 연동" 오른쪽 값. 지금 연결할 수 있는 POS 는 토스 POS 하나라 분모는 1 이다 (금융 연동은 POS 가 아니라 세지 않는다).
 * 목록은 GET /integrations?provider=TOSS_PLACE. 해제한 연동은 빼고, 오류 · 만료만 있으면 확인이 필요하다고 덧붙인다. 아직 못 읽었으면 빈 값
 */
const SUPPORTED_POS = 1
export function posConnectionSummary(integrations) {
  if (!integrations) return ''
  const connected = integrations.some((entry) => entry.status === 'CONNECTED') ? 1 : 0
  const broken = !connected && integrations.some((entry) => entry.status === 'ERROR' || entry.status === 'EXPIRED')
  return `${connected}/${SUPPORTED_POS} 연결${broken ? ' · 확인 필요' : ''}`
}
