import assert from 'node:assert/strict'
import test from 'node:test'
import { createJSONStorage } from 'zustand/middleware'
import { AI_FEATURES, assistantFeatureForPath, assistantReducer, initialAssistantState } from './assistantModel.js'
import { createAiAssistantStore } from '../../store/useAiAssistantStore.js'

const home = () => initialAssistantState({ pathname: '/', key: 'home' })

test('홈과 다른 화면 모두 처음에는 사이드 버튼만 표시한다', () => {
  assert.equal(home().isBubbleOpen, false)
  assert.equal(home().mode, 'picker')
  assert.equal(initialAssistantState({ pathname: '/finance', key: 'sales' }).isBubbleOpen, false)
})

test('날씨 분석을 제외한 기능 선택 → 목적지 안내 → 닫기', () => {
  assert.deepEqual(AI_FEATURES.map((feature) => feature.to), [
    '/inventory#shortage-overview', '/menu/recommendations#ai-menu-recommendations',
    '/finance#ai-sales-analysis', '/#ai-operations', '/benefits#ai-benefit-recommendations',
  ])
  for (const feature of AI_FEATURES) {
    const selected = assistantReducer(home(), { type: 'SELECT', featureId: feature.id })
    assert.equal(selected.isBubbleOpen, false)
    const arrived = assistantReducer(selected, { type: 'ARRIVE', key: feature.id, pathname: feature.to.split('#')[0], guidedTarget: feature.id })
    assert.equal(arrived.activeGuidedFeature, feature.id)
    assert.equal(arrived.isBubbleOpen, true)
    assert.equal(arrived.mode, 'guidance')
    assert.equal(arrived.pendingGuidedFeature, null)
    const closed = assistantReducer(arrived, { type: 'CLOSE' })
    assert.equal(closed.isBubbleOpen, false)
    assert.equal(closed.activeGuidedFeature, null)
  }
})

test('직접 탭 이동은 자동으로 열지 않고 버튼을 누르면 기능 목록을 연다', () => {
  let state = assistantReducer(home(), { type: 'ARRIVE', key: 'direct', pathname: '/finance' })
  assert.equal(state.isBubbleOpen, false)
  state = assistantReducer(state, { type: 'OPEN', pathname: '/finance' })
  assert.equal(state.isBubbleOpen, true)
  assert.equal(state.mode, 'picker')
  assert.equal(state.activeGuidedFeature, 'SALES')
  state = assistantReducer(state, { type: 'ARRIVE', key: 'back-home', pathname: '/' })
  assert.equal(state.isBubbleOpen, false)
  assert.equal(assistantReducer(state, { type: 'OPEN', pathname: '/' }).mode, 'picker')
})

test('뒤로가기·새로고침의 오래된 guidedTarget이나 잘못된 목적지로 자동 안내하지 않는다', () => {
  let state = assistantReducer(home(), { type: 'SELECT', featureId: 'MENU' })
  state = assistantReducer(state, { type: 'ARRIVE', key: 'menu', pathname: '/menu/recommendations', guidedTarget: 'MENU' })
  state = assistantReducer(state, { type: 'ARRIVE', key: 'sales', pathname: '/finance' })
  assert.equal(assistantReducer(state, { type: 'ARRIVE', key: 'menu', pathname: '/menu/recommendations', guidedTarget: 'MENU' }).isBubbleOpen, false)
  const fresh = initialAssistantState({ pathname: '/menu/recommendations', key: 'fresh' })
  assert.equal(assistantReducer(fresh, { type: 'ARRIVE', key: 'fresh', pathname: '/menu/recommendations', guidedTarget: 'MENU' }).isBubbleOpen, false)
  const pending = assistantReducer(home(), { type: 'SELECT', featureId: 'MENU' })
  assert.equal(assistantReducer(pending, { type: 'ARRIVE', key: 'wrong', pathname: '/finance', guidedTarget: 'MENU' }).isBubbleOpen, false)
})

test('같은 화면 경유도 한 번만 안내하고 닫은 뒤 재렌더로 다시 열지 않는다', () => {
  const pending = assistantReducer(home(), { type: 'SELECT', featureId: 'OPERATIONS' })
  const arrived = assistantReducer(pending, { type: 'ARRIVE', key: 'same-home', pathname: '/', guidedTarget: 'OPERATIONS' })
  assert.equal(arrived.activeGuidedFeature, 'OPERATIONS')
  const closed = assistantReducer(arrived, { type: 'CLOSE' })
  assert.equal(assistantReducer(closed, { type: 'ARRIVE', key: 'same-home', pathname: '/', guidedTarget: 'OPERATIONS' }).isBubbleOpen, false)
})

test('탭 별칭과 구체적인 혜택 경로를 우선하며 잘못된 기능 선택은 무시한다', () => {
  for (const [path, id] of [['/inventory', 'ORDER'], ['/receiving', 'ORDER'], ['/orders/5', 'ORDER'], ['/menu/41/edit', 'MENU'], ['/finance/funds', 'SALES'], ['/sales/costs', 'SALES'], ['/home/calm', 'OPERATIONS'], ['/sales/promotions', 'BENEFITS'], ['/promotions/15', 'BENEFITS']]) {
    assert.equal(assistantFeatureForPath(path)?.id, id)
  }
  assert.equal(assistantFeatureForPath('/settings'), undefined)
  assert.equal(assistantFeatureForPath('/weather'), undefined)
  assert.equal(assistantReducer(home(), { type: 'SELECT', featureId: 'WEATHER' }).pendingGuidedFeature, null)
  const state = home()
  assert.equal(assistantReducer(state, { type: 'SELECT', featureId: 'UNKNOWN' }), state)
})

test('OFF와 회원·세션·매장 초기화는 경유 상태를 남기지 않는다', () => {
  const pending = assistantReducer(home(), { type: 'SELECT', featureId: 'MENU' })
  const disabled = assistantReducer(pending, { type: 'ENABLED', enabled: false, pathname: '/' })
  assert.equal(disabled.isBubbleOpen, false)
  assert.equal(disabled.pendingGuidedFeature, null)
  assert.equal(assistantReducer(disabled, { type: 'ENABLED', enabled: true, pathname: '/menu' }).isBubbleOpen, false)
  const nextScope = initialAssistantState({ pathname: '/menu/recommendations', key: 'same' })
  assert.equal(nextScope.activeGuidedFeature, null)
  assert.equal(nextScope.isBubbleOpen, false)
})

test('기기 설정은 표시 여부와 좌우 방향·세로 비율만 복원한다', () => {
  const records = new Map()
  const storage = createJSONStorage(() => ({ getItem: (key) => records.get(key) ?? null, setItem: (key, value) => records.set(key, value), removeItem: (key) => records.delete(key) }))
  const first = createAiAssistantStore(storage)
  assert.equal(first.getState().isAssistantEnabled, true)
  first.getState().setAssistantDock({ side: 'left', ratio: 0.4 })
  first.getState().setAssistantEnabled(false)
  const saved = JSON.parse(records.get('nansogong-ai-assistant'))
  assert.deepEqual(saved.state, { isAssistantEnabled: false, assistantDock: { side: 'left', ratio: 0.4 } })
  const second = createAiAssistantStore(storage)
  assert.equal(second.getState().isAssistantEnabled, false)
  assert.deepEqual(second.getState().assistantDock, { side: 'left', ratio: 0.4 })
  second.getState().setAssistantEnabled(true)
  assert.equal(createAiAssistantStore(storage).getState().isAssistantEnabled, true)
})

test('예전 자유 좌표를 무시하고 기본 도킹 위치와 표시 설정을 복원한다', () => {
  const records = new Map([['nansogong-ai-assistant', JSON.stringify({ state: { isAssistantEnabled: false, assistantPosition: { x: 0.25, y: 0.75 } } })]])
  const storage = createJSONStorage(() => ({ getItem: (key) => records.get(key) ?? null, setItem: (key, value) => records.set(key, value) }))
  const store = createAiAssistantStore(storage)
  assert.equal(store.getState().isAssistantEnabled, false)
  assert.equal(store.getState().assistantPosition, undefined)
  store.getState().setAssistantEnabled(true)
  assert.deepEqual(JSON.parse(records.get('nansogong-ai-assistant')).state, { isAssistantEnabled: true, assistantDock: { side: 'right', ratio: 0.75 } })
})

test('도우미의 매출 기능명과 경유 강조는 진단 명칭·실제 이동 의도를 따른다', () => {
  assert.equal(AI_FEATURES.find((feature) => feature.id === 'SALES').label, 'AI 매출 진단')
  assert.deepEqual(AI_FEATURES.filter((feature) => feature.highlightOnOpen).map((feature) => feature.id), ['SALES', 'BENEFITS'])
  const pending = assistantReducer(home(), { type: 'SELECT', featureId: 'SALES' })
  const arrived = assistantReducer(pending, { type: 'ARRIVE', key: 'guided-sales', pathname: '/finance', guidedTarget: 'SALES' })
  assert.equal(arrived.guidedArrivalKey, 'guided-sales')
  assert.equal(assistantReducer(arrived, { type: 'OPEN', pathname: '/finance' }).guidedArrivalKey, null)
})

test('AI 작업 완료 알림은 말풍선으로 열고, 화면을 옮겨도 닫을 때까지 남는다', () => {
  let state = assistantReducer(home(), { type: 'NOTICE' })
  assert.equal(state.isBubbleOpen, true)
  assert.equal(state.mode, 'notice')
  state = assistantReducer(state, { type: 'ARRIVE', key: 'menu', pathname: '/menu' })
  assert.equal(state.isBubbleOpen, true)
  assert.equal(state.mode, 'notice')
  assert.equal(state.routeKey, 'menu')
  state = assistantReducer(state, { type: 'CLOSE' })
  assert.equal(state.isBubbleOpen, false)
  state = assistantReducer(state, { type: 'ARRIVE', key: 'home2', pathname: '/' })
  assert.equal(state.isBubbleOpen, false)
})

test('AI 작업 진행 중 안내는 다른 말풍선을 가로막지 않고, 끝나면 완료 알림으로 바뀐다', () => {
  let state = assistantReducer(home(), { type: 'WORKING' })
  assert.equal(state.isBubbleOpen, true)
  assert.equal(state.mode, 'working')
  state = assistantReducer(state, { type: 'ARRIVE', key: 'menu', pathname: '/menu' })
  assert.equal(state.mode, 'working')
  assert.equal(state.isBubbleOpen, true)
  state = assistantReducer(state, { type: 'NOTICE' })
  assert.equal(state.mode, 'notice')
  assert.equal(assistantReducer(state, { type: 'WORK_DONE' }).isBubbleOpen, true)
  const picker = assistantReducer(home(), { type: 'OPEN', pathname: '/' })
  assert.equal(assistantReducer(picker, { type: 'WORKING' }).mode, 'picker')
  const closed = assistantReducer(assistantReducer(home(), { type: 'WORKING' }), { type: 'WORK_DONE' })
  assert.equal(closed.isBubbleOpen, false)
  assert.equal(assistantReducer(closed, { type: 'OPEN', pathname: '/', working: true }).mode, 'working')
})

test('AI 작업이 도는 동안에도 진행 중 안내의 [AI 기능 고르기]로 다섯 기능 선택을 연다', () => {
  const working = assistantReducer(home(), { type: 'OPEN', pathname: '/', working: true })
  const picker = assistantReducer(working, { type: 'PICKER' })
  assert.equal(picker.isBubbleOpen, true)
  assert.equal(picker.mode, 'picker')
  assert.equal(assistantReducer(picker, { type: 'WORKING' }).mode, 'picker')   // 고르는 중에는 진행 중 안내가 끼어들지 않는다
})
