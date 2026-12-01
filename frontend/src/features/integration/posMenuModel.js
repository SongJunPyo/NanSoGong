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
