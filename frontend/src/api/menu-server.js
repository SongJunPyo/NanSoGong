import { storePath } from './store-path.js'
import { createAgentApi } from './agent-server.js'
import { createInventoryApi } from './inventory-server.js'

/**
 * 메뉴 · 옵션 · 카테고리 · 레시피 · 원가 · 메뉴 분석 · AI 신메뉴 · 메뉴 개선 추천의 HTTP 계약 (UF-15 · UF-16).
 * 레시피 초안은 AI 작업으로 시작하고, 진행 · 결과는 공통 AI 작업 · 제안 조회로 읽는다 (domain.md AI 작업 · 제안 조회).
 */
export function createMenuApi(request) {
  const agentApi = createAgentApi(request)
  const inventoryApi = createInventoryApi(request)
  const store = storePath
  const menus = (storeId) => `${store(storeId)}/menus`
  const menu = (storeId, menuId) => `${menus(storeId)}/${encodeURIComponent(menuId)}`
  const json = (method, body) => ({ method, body: JSON.stringify(body) })

  return {
    getMenus: (storeId, { signal } = {}) => request(menus(storeId), { signal }),
    createMenu: (storeId, body) => request(menus(storeId), json('POST', body)),
    updateMenu: (storeId, menuId, body) => request(menu(storeId, menuId), json('PUT', body)),
    changeSaleStatus: (storeId, menuId, saleStatus) => request(`${menu(storeId, menuId)}/sale-status`, json('PATCH', { saleStatus })),
    deleteMenu: (storeId, menuId) => request(menu(storeId, menuId), { method: 'DELETE' }),
    restoreMenu: (storeId, menuId) => request(`${menu(storeId, menuId)}/restore`, { method: 'POST' }),
    createOption: (storeId, menuId, body) => request(`${menu(storeId, menuId)}/options`, json('POST', body)),
    updateOption: (storeId, menuId, optionId, body) => request(`${menu(storeId, menuId)}/options/${encodeURIComponent(optionId)}`, json('PUT', body)),

    getCategories: (storeId, { signal } = {}) => request(`${menus(storeId)}/categories`, { signal }),
    createCategory: (storeId, body) => request(`${menus(storeId)}/categories`, json('POST', body)),

    getRecipe: (storeId, menuId, { signal } = {}) => request(`${menu(storeId, menuId)}/recipe`, { signal }),
    saveRecipe: (storeId, menuId, { items, suggestionId = null }) => request(`${menu(storeId, menuId)}/recipe`, json('PUT', { items, suggestionId })),
    getCost: (storeId, menuId, { signal } = {}) => request(`${menu(storeId, menuId)}/cost`, { signal }),

    requestRecipeDraft: (storeId, menuId) => request(`${menu(storeId, menuId)}/recipe-drafts`, { method: 'POST' }),
    /** 이 메뉴의 진행 중인 초안 작업 (#574): { runningJob }, 없으면 null */
    getRecipeDraftRunningJob: (storeId, menuId, { signal } = {}) => request(`${menu(storeId, menuId)}/recipe-drafts/running-job`, { signal }),
    getAgentJob: agentApi.getJob,
    getSuggestion: agentApi.getSuggestion,
    // 요즘 카페 트렌드 키워드 (#441): 서버가 보관한 전국 공통 결과를 읽기만 한다. 없으면 { baseDate: null, keywords: [] }
    getTrendKeywords: (storeId, { signal } = {}) => request(`${store(storeId)}/agent/trend-keywords`, { signal }),

    // AI 신메뉴 추천 (#133 API, UF-16 2~5단계)
    startNewMenuSuggestion: (storeId, { focus, direction, menuGroup, itemIds, keyword } = {}) => request(`${menus(storeId)}/new-menu-suggestions`, json('POST', {
      focus: focus?.trim() || null, direction, menuGroup, itemIds, keyword,
    })),
    /** 진행 중인 신메뉴 추천 작업 (#574): { runningJob }, 없으면 null */
    getNewMenuRunningJob: (storeId, { signal } = {}) => request(`${menus(storeId)}/new-menu-suggestions/running-job`, { signal }),
    getNewMenuSuggestions: (storeId, { signal } = {}) => request(`${menus(storeId)}/new-menu-suggestions`, { signal }),
    getNewMenuSuggestion: (storeId, suggestionId, { signal } = {}) => request(`${menus(storeId)}/new-menu-suggestions/${encodeURIComponent(suggestionId)}`, { signal }),
    getSearchTrends: (storeId, body, { signal } = {}) => request(`${menus(storeId)}/search-trends`, { ...json('POST', body), signal }),
    addSuggestedMenu: (storeId, suggestionId, { menu, items }) => request(`${menus(storeId)}/new-menu-suggestions/${encodeURIComponent(suggestionId)}/menus`, json('POST', { menu, items })),
    getMenuSetting: (storeId, { signal } = {}) => request(`${menus(storeId)}/settings`, { signal }),
    updateMenuSetting: (storeId, targetCostRate) => request(`${menus(storeId)}/settings`, json('PUT', { targetCostRate })),
    /** 그룹별 목표 원가율 (우유 없는 음료 · 우유 든 음료 · 디저트). 세 칸을 한 번에 보내고 null 은 비운다 */
    updateGroupCostRates: (storeId, { drinkCostRate = null, milkDrinkCostRate = null, dessertCostRate = null }) =>
      request(`${menus(storeId)}/settings/group-cost-rates`, json('PUT', { drinkCostRate, milkDrinkCostRate, dessertCostRate })),

    // AI 메뉴 개선 추천: 기존 결과를 먼저 읽고 명시적 요청 때만 기존 시작 API를 호출한다.
    getImproveCandidates: (storeId, { signal } = {}) => request(`${menus(storeId)}/improve-candidates`, { signal }),
    startImproveSuggestion: (storeId, menuId) => request(`${menu(storeId, menuId)}/improve-suggestions`, json('POST', {})),
    getImproveSuggestions: (storeId, menuId, { signal } = {}) => request(`${menu(storeId, menuId)}/improve-suggestions`, { signal }),
    /** 이 메뉴의 진행 중인 개선 추천 작업 (#574, 05:00 자동 시작 포함): { runningJob }, 없으면 null */
    getImproveRunningJob: (storeId, menuId, { signal } = {}) => request(`${menu(storeId, menuId)}/improve-suggestions/running-job`, { signal }),
    getImproveSuggestion: (storeId, menuId, suggestionId, { signal } = {}) =>
      request(`${menu(storeId, menuId)}/improve-suggestions/${encodeURIComponent(suggestionId)}`, { signal }),

    getAnalysis: (storeId, { from, to, group = 'ALL' }, { signal } = {}) => {
      const params = new URLSearchParams({ from, to })
      if (group && group !== 'ALL') params.set('group', group)
      return request(`${menus(storeId)}/analysis?${params}`, { signal })
    },

    /** 레시피 재료로 고를 사용 중 품목 (품목 도메인 API를 읽기만 한다. 한 매장 품목은 한 페이지 안에 든다고 본다) */
    getRecipeItems: async (storeId, { signal } = {}) => {
      const page = await inventoryApi.getItems(storeId, { active: true, size: 500, sort: 'name' }, { signal })
      return page?.content ?? []
    },
  }
}
