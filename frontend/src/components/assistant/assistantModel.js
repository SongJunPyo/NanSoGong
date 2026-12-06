import { activeTabForPath } from '../../utils/navigation.js'

export const AI_FEATURES = [
  // 발주 추천은 재고 관리의 [AI 발주 추천] 팝업으로 연다 (#shortage-overview 로 오면 그 팝업이 열린다). goLabel: 다른 화면에서 보이는 이동 버튼 글자
  { id: 'ORDER', label: 'AI 발주 추천', goLabel: 'AI 발주 추천 목록', description: '부족 재고와 적정 발주량 확인', to: '/inventory#shortage-overview', tab: '/inventory', also: ['/orders', '/receiving'], anchor: 'shortage-overview', guidance: '부족한 재고마다 발주처 · 추천 수량 · 예상 금액을 한눈에 확인해 보세요. 품목 줄의 [발주 신청]으로 바로 주문할 수 있어요.' },
  { id: 'MENU', label: 'AI 메뉴 추천', description: '재료·매출에 맞는 메뉴 추천', to: '/menu/recommendations#ai-menu-recommendations', tab: '/menu', anchor: 'ai-menu-recommendations', guidance: '매장 재료와 매출 흐름을 바탕으로 메뉴를 추천받을 수 있어요. 받은 추천과 근거를 함께 확인해 보세요!' },
  { id: 'SALES', label: 'AI 매출 진단', description: '매출 원인 진단과 운영 제안', to: '/finance#ai-sales-analysis', tab: '/finance', also: ['/sales'], anchor: 'ai-sales-analysis', highlightOnOpen: true, guidance: '강조된 AI 매출 진단 버튼을 눌러 매출 변화의 원인을 확인해 보세요. 필요한 주제를 고르면 운영 제안도 받을 수 있어요.' },
  { id: 'OPERATIONS', label: 'AI 운영 제안', description: '날씨·주변 일정으로 운영 준비', to: '/#ai-operations', tab: '/', also: ['/home/calm'], anchor: 'ai-operations', guidance: '오늘의 매장 현황과 날씨, 주변 행사 일정을 함께 확인해 보세요. 운영 준비에 필요한 정보를 모아뒀어요!' },
  { id: 'BENEFITS', label: 'AI 쿠폰 추천', description: '매장에 맞는 쿠폰·할인 추천', to: '/benefits#ai-benefit-recommendations', tab: '/benefits', also: ['/promotions', '/sales/promotions'], anchor: 'ai-benefit-recommendations', highlightOnOpen: true, guidance: '지금 매장에 어울리는 쿠폰·할인을 추천받을 수 있어요. 조건과 예산을 확인하며 한번 만들어 볼까요?' },
  { id: 'WEATHER', label: 'AI 날씨 분석', description: '매장 날씨와 수요 참고 확인', to: '/#ai-weather-analysis', tab: '/weather', anchor: 'ai-weather-analysis', guidance: '강조된 상단 날씨 버튼을 눌러 매장 예보와 날씨별 수요 참고를 확인해 보세요. 현재 예보와 시연 분석을 구분해 보여드려요.' },
]

export const assistantFeature = (id) => AI_FEATURES.find((feature) => feature.id === id)
export const isAssistantHome = (pathname) => pathname === '/' || pathname === '/home/calm'

export function assistantFeatureForPath(pathname) {
  const tab = activeTabForPath(AI_FEATURES.map((feature) => ({ ...feature, to: feature.tab })), pathname)
  return assistantFeature(tab?.id)
}

export function initialAssistantState({ pathname, key }) {
  return { isBubbleOpen: isAssistantHome(pathname), activeGuidedFeature: null, pendingGuidedFeature: null, mode: 'welcome', routeKey: key, guidedArrivalKey: null }
}

/** 경유 의도는 메모리에서 한 번만 소비한다. 뒤로가기의 오래된 history.state로 다시 열지 않는다. */
export function assistantReducer(state, action) {
  switch (action.type) {
    case 'SELECT':
      return assistantFeature(action.featureId) ? { ...state, pendingGuidedFeature: action.featureId, isBubbleOpen: false } : state
    case 'ARRIVE': {
      if (state.routeKey === action.key) return state
      const feature = assistantFeature(state.pendingGuidedFeature)
      const guided = feature && action.guidedTarget === feature.id && action.pathname === feature.to.split('#')[0]
      return { ...state, routeKey: action.key, pendingGuidedFeature: null, guidedArrivalKey: guided ? action.key : null, activeGuidedFeature: guided ? feature.id : null, isBubbleOpen: Boolean(guided), mode: 'guidance' }
    }
    case 'OPEN': {
      const feature = assistantFeatureForPath(action.pathname)
      return { ...state, isBubbleOpen: true, guidedArrivalKey: null, mode: isAssistantHome(action.pathname) || !feature ? 'picker' : 'guidance', activeGuidedFeature: feature?.id ?? null }
    }
    case 'PICKER':
      return { ...state, isBubbleOpen: true, mode: 'picker' }
    case 'CLOSE':
      return { ...state, isBubbleOpen: false, activeGuidedFeature: null, pendingGuidedFeature: null, guidedArrivalKey: null }
    case 'ENABLED':
      return { ...state, isBubbleOpen: Boolean(action.enabled && isAssistantHome(action.pathname)), activeGuidedFeature: null, pendingGuidedFeature: null, guidedArrivalKey: null, mode: 'welcome' }
    default:
      return state
  }
}
