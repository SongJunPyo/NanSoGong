import { activeTabForPath } from '../../utils/navigation.js'

export const AI_FEATURES = [
  // 발주 추천은 재고 관리의 [AI 발주 추천] 팝업으로 연다 (#shortage-overview 로 오면 그 팝업이 열린다). goLabel: 다른 화면에서 보이는 이동 버튼 글자
  { id: 'ORDER', label: 'AI 발주 추천', goLabel: 'AI 발주 추천 목록', description: '부족 재고와 적정 발주량 확인', to: '/inventory#shortage-overview', tab: '/inventory', also: ['/orders', '/receiving'], anchor: 'shortage-overview', guidance: '부족한 재고마다 발주처 · 추천 수량 · 예상 금액을 한눈에 확인해 보세요. 부족 품목을 눌러 [발주 추천 받기]로 살 곳과 수량을 받아 보세요.' },
  { id: 'MENU', label: 'AI 메뉴 추천', description: '재료·매출에 맞는 메뉴 추천', to: '/menu/recommendations#ai-menu-recommendations', tab: '/menu', anchor: 'ai-menu-recommendations', guidance: '매장 재료와 매출 흐름을 바탕으로 메뉴를 추천받을 수 있어요. 받은 추천과 근거를 함께 확인해 보세요!' },
  { id: 'SALES', label: 'AI 매출 진단', description: '매출 원인 진단과 운영 제안', to: '/finance#ai-sales-analysis', tab: '/finance', also: ['/sales'], anchor: 'ai-sales-analysis', highlightOnOpen: true, guidance: '강조된 박스의 AI 매출 진단 버튼을 눌러 매출 변화의 원인을 확인해 보세요. 화살표나 좌우 스와이프로 운영 제안도 확인할 수 있어요.' },
  { id: 'OPERATIONS', label: 'AI 운영 제안', description: '지금 확인할 매장 운영 제안', to: '/#ai-operations', tab: '/', also: ['/home/calm'], anchor: 'ai-operations', guidance: '지금 확인할 운영 제안과 부족 재고를 확인해 주세요. 더 보기에서 전체 제안을 볼 수 있습니다.' },
  { id: 'BENEFITS', label: 'AI 쿠폰 추천', description: '매장에 맞는 쿠폰·할인 추천', to: '/benefits#ai-benefit-recommendations', tab: '/benefits', also: ['/promotions', '/sales/promotions'], anchor: 'ai-benefit-recommendations', highlightOnOpen: true, guidance: '지금 매장에 어울리는 쿠폰·할인을 추천받을 수 있어요. 조건과 예산을 확인하며 한번 만들어 볼까요?' },
]

export const assistantFeature = (id) => AI_FEATURES.find((feature) => feature.id === id)

export function assistantFeatureForPath(pathname) {
  const tab = activeTabForPath(AI_FEATURES.map((feature) => ({ ...feature, to: feature.tab })), pathname)
  return assistantFeature(tab?.id)
}

export function initialAssistantState({ key }) {
  return { isBubbleOpen: false, activeGuidedFeature: null, pendingGuidedFeature: null, mode: 'picker', routeKey: key, guidedArrivalKey: null }
}

/** 경유 의도는 메모리에서 한 번만 소비한다. 뒤로가기의 오래된 history.state로 다시 열지 않는다. */
export function assistantReducer(state, action) {
  switch (action.type) {
    case 'SELECT':
      return assistantFeature(action.featureId) ? { ...state, pendingGuidedFeature: action.featureId, isBubbleOpen: false } : state
    case 'ARRIVE': {
      if (state.routeKey === action.key) return state
      // AI 작업 완료 알림 · 진행 중 안내는 사장님이 확인하거나 닫을 때까지 화면을 옮겨도 남긴다
      if (state.isBubbleOpen && (state.mode === 'notice' || state.mode === 'working')) return { ...state, routeKey: action.key, pendingGuidedFeature: null }
      const feature = assistantFeature(state.pendingGuidedFeature)
      const guided = feature && action.guidedTarget === feature.id && action.pathname === feature.to.split('#')[0]
      return { ...state, routeKey: action.key, pendingGuidedFeature: null, guidedArrivalKey: guided ? action.key : null, activeGuidedFeature: guided ? feature.id : null, isBubbleOpen: Boolean(guided), mode: 'guidance' }
    }
    case 'OPEN': {
      // AI 추천 · 진단 작업이 도는 동안 캐릭터를 누르면 진행 중 안내를 다시 보여 준다. 기능 선택은 안내의 [AI 기능 고르기](PICKER)로 연다
      if (action.working) return { ...state, isBubbleOpen: true, guidedArrivalKey: null, mode: 'working', activeGuidedFeature: null }
      const feature = assistantFeatureForPath(action.pathname)
      return { ...state, isBubbleOpen: true, guidedArrivalKey: null, mode: 'picker', activeGuidedFeature: feature?.id ?? null }
    }
    case 'NOTICE':
      return { ...state, isBubbleOpen: true, mode: 'notice', activeGuidedFeature: null, pendingGuidedFeature: null, guidedArrivalKey: null }
    // AI 추천 · 진단 작업(신메뉴 · 쿠폰 · 매출 진단 · 운영 제안 · 발주 · 주문서 · 레시피 초안 · 메뉴 개선) 진행 중 안내. 사장님이 다른 말풍선을 보고 있으면 끼어들지 않는다
    case 'WORKING':
      if (state.isBubbleOpen && state.mode !== 'working') return state
      return { ...state, isBubbleOpen: true, mode: 'working', activeGuidedFeature: null, pendingGuidedFeature: null, guidedArrivalKey: null }
    case 'WORK_DONE':
      return state.isBubbleOpen && state.mode === 'working' ? { ...state, isBubbleOpen: false } : state
    case 'PICKER':
      return { ...state, isBubbleOpen: true, mode: 'picker' }
    case 'CLOSE':
      return { ...state, isBubbleOpen: false, activeGuidedFeature: null, pendingGuidedFeature: null, guidedArrivalKey: null }
    case 'ENABLED':
      return { ...state, isBubbleOpen: false, activeGuidedFeature: null, pendingGuidedFeature: null, guidedArrivalKey: null, mode: 'picker' }
    default:
      return state
  }
}
