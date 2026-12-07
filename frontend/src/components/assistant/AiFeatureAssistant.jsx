import { useEffect, useId, useReducer, useRef } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { ArrowRight, BarChart3, ChefHat, ClipboardList, CloudSun, Sparkles, Ticket, X } from 'lucide-react'
import rightMascot from '@/assets/ai-assistant-dock-right.png'
import leftMascot from '@/assets/ai-assistant-dock-left.png'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { toast } from '@/components/ui/toast'
import { AI_FEATURES, assistantFeature, assistantReducer, initialAssistantState } from './assistantModel'
import useAssistantPosition from './useAssistantPosition'
import { useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'
import './assistant.css'

const ICONS = { ORDER: ClipboardList, MENU: ChefHat, SALES: BarChart3, OPERATIONS: Sparkles, BENEFITS: Ticket, WEATHER: CloudSun }

/** 실행 버튼이 아닌 탐색 도우미. 추천 생성·승인·유료 분석은 목적지의 기존 버튼에서만 한다. */
export default function AiFeatureAssistant() {
  const location = useLocation()
  const navigate = useNavigate()
  const isAssistantEnabled = useAiAssistantStore((state) => state.isAssistantEnabled)
  const setAssistantEnabled = useAiAssistantStore((state) => state.setAssistantEnabled)
  const isVisible = isAssistantEnabled && location.pathname !== '/settings' && !location.pathname.startsWith('/settings/')
  const [view, dispatch] = useReducer(assistantReducer, location, initialAssistantState)
  const { isBubbleOpen, activeGuidedFeature, mode, guidedArrivalKey } = view
  const trigger = useRef(null)
  const pickerHeading = useRef(null)
  const enabledBefore = useRef(isAssistantEnabled)
  const panelId = useId()
  const currentFeature = assistantFeature(activeGuidedFeature)
  const notice = useAiJobNoticeStore((state) => state.notice)
  const clearNotice = useAiJobNoticeStore((state) => state.clearNotice)
  const { root, bubble, dockSide, dragHandlers, consumeDragClick } = useAssistantPosition(isBubbleOpen, isVisible, () => dispatch({ type: 'CLOSE' }))

  // AI 작업 완료 알림 (AiJobAlerts): 도우미가 보이는 화면이면 말풍선으로 띄운다
  useEffect(() => {
    if (isVisible && notice) dispatch({ type: 'NOTICE' })
  }, [isVisible, notice])
  // 완료 알림 말풍선이 어떤 길로든 닫히면(X · Esc · 끌기 · 결과 보러 가기) 알림을 지운다
  const noticeShown = useRef(false)
  useEffect(() => {
    const shown = isBubbleOpen && mode === 'notice'
    if (noticeShown.current && !shown) clearNotice()
    noticeShown.current = shown
  }, [isBubbleOpen, mode, clearNotice])
  const openNotice = () => {
    const link = notice?.link
    dispatch({ type: 'CLOSE' })
    if (link) navigate(link)
  }

  useEffect(() => {
    dispatch({ type: 'ARRIVE', key: location.key, pathname: location.pathname, guidedTarget: location.state?.guidedTarget })
  }, [location.key, location.pathname, location.state?.guidedTarget])

  useEffect(() => {
    if (enabledBefore.current === isAssistantEnabled) return
    enabledBefore.current = isAssistantEnabled
    dispatch({ type: 'ENABLED', enabled: isAssistantEnabled, pathname: location.pathname })
  }, [isAssistantEnabled, location.pathname])

  useEffect(() => {
    if (!isVisible || !isBubbleOpen) return
    // 완료 알림은 다른 곳을 눌러도 닫지 않는다 (확인하거나 X 로 닫을 때까지)
    const outside = (event) => { if (mode !== 'notice' && !root.current?.contains(event.target)) dispatch({ type: 'CLOSE' }) }
    const escape = (event) => {
      // 기존 상세 창이 열렸다면 그 창의 Escape 동작을 우선한다.
      if (event.key !== 'Escape' || document.querySelector('[aria-modal="true"]')) return
      dispatch({ type: 'CLOSE' })
      if (root.current?.contains(document.activeElement)) trigger.current?.focus({ preventScroll: true })
    }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('keydown', escape)
    return () => { document.removeEventListener('pointerdown', outside); document.removeEventListener('keydown', escape) }
  }, [isVisible, isBubbleOpen, root, mode])

  useEffect(() => {
    if (isVisible && isBubbleOpen && mode === 'picker') {
      pickerHeading.current?.focus({ preventScroll: true })
    }
  }, [isVisible, isBubbleOpen, mode])

  useEffect(() => {
    if (!isVisible || !isBubbleOpen || mode !== 'guidance' || !currentFeature || (guidedArrivalKey !== location.key && !currentFeature.highlightOnOpen)) return
    let highlighted, timer
    const clear = () => { highlighted?.classList.remove('assistant-guided-target'); clearTimeout(timer) }
    const focusTarget = () => {
      const area = document.getElementById(currentFeature.anchor)
      if (!area) return false
      const target = area.matches('.assistant-guidance-area') ? area : area.querySelector('.assistant-guidance-area') ?? area
      target.scrollIntoView({ block: 'center', behavior: 'instant' })
      area.focus({ preventScroll: true })
      highlighted = target
      target.classList.add('assistant-guided-target')
      target.addEventListener('click', clear, { once: true })
      timer = setTimeout(clear, 2800)
      return true
    }
    // 목적지의 지연 로딩만 기다린다. 버튼 상태와 관계없이 카드 영역을 한 번 안내한다.
    const observer = new MutationObserver(() => { if (focusTarget()) observer.disconnect() })
    if (!focusTarget()) observer.observe(document.body, { childList: true, subtree: true })
    return () => { observer.disconnect(); clear(); highlighted?.removeEventListener('click', clear) }
  }, [isVisible, isBubbleOpen, currentFeature, guidedArrivalKey, location.key, mode])

  const close = () => { dispatch({ type: 'CLOSE' }); trigger.current?.focus({ preventScroll: true }) }
  // 화면을 가릴 때 바로 내린다. 설정의 'AI 기능 도우미' 스위치를 끈 것과 같고 토스트에서 되돌릴 수 있다.
  const hide = () => {
    setAssistantEnabled(false)
    toast('AI 도우미를 숨겼어요. 설정에서 다시 켤 수 있어요.', { tone: 'info', undo: () => setAssistantEnabled(true) })
  }
  const choose = (feature) => {
    dispatch({ type: 'SELECT', featureId: feature.id })
    navigate(feature.to, { state: { guidedTarget: feature.id } })
  }

  if (!isVisible) return null
  return <div ref={root} className="ai-feature-assistant" data-dock={dockSide}>
    {isBubbleOpen && <section ref={bubble} id={panelId} aria-label="AI 기능 도우미 안내" className={`assistant-bubble ${mode === 'picker' ? 'assistant-picker' : ''}`}>
      <div className="assistant-header">
        <h2 ref={mode === 'picker' ? pickerHeading : undefined} tabIndex={mode === 'picker' ? -1 : undefined} className="assistant-picker-heading">{mode === 'picker' ? '필요한 AI 기능을 골라보세요' : mode === 'notice' ? notice?.title ?? 'AI 작업이 끝났어요' : currentFeature?.label ?? 'AI 기능 도우미'}</h2>
        <button type="button" onClick={close} aria-label="AI 도우미 말풍선 닫기" className="assistant-close"><X size={16} aria-hidden="true" /></button>
      </div>
      {mode === 'picker' ? <>
        <ul className="assistant-feature-list">
          {AI_FEATURES.map((feature) => {
            const Icon = ICONS[feature.id]
            return <li key={feature.id}><button type="button" onClick={() => choose(feature)} aria-current={currentFeature?.id === feature.id ? 'page' : undefined} className="assistant-feature">
              <Icon size={18} className="shrink-0 text-woori-blue" aria-hidden="true" />
              <span className="min-w-0 flex-1"><strong className="assistant-feature-label block font-bold">{feature.label}</strong><span className="assistant-feature-description block text-ink-sub">{feature.description}</span></span>
              <ArrowRight size={14} className="shrink-0 text-ink-mute" aria-hidden="true" />
            </button></li>
          })}
        </ul>
      </> : mode === 'notice' ? <div className="assistant-guidance-content">
        <p role="status" className="assistant-guidance-text">{notice?.body}</p>
        {notice?.link && <button type="button" className="assistant-guidance-link" onClick={openNotice}>결과 보러 가기 ›</button>}
      </div> : <div className="assistant-guidance-content">
        <p role="status" className="assistant-guidance-text">{currentFeature?.guidance}</p>
        {currentFeature && location.pathname !== currentFeature.to.split('#')[0] && <button type="button" className="assistant-guidance-link" onClick={() => choose(currentFeature)}>{currentFeature.goLabel ?? `${currentFeature.label} 화면으로 가기`} ›</button>}
        <button type="button" className="assistant-more" onClick={() => dispatch({ type: 'PICKER' })}>다른 AI 기능 고르기<ArrowRight size={14} aria-hidden="true" /></button>
      </div>}
    </section>}
    <button ref={trigger} type="button" aria-label={isBubbleOpen ? 'AI 기능 도우미 접기' : 'AI 기능 도우미 열기'} aria-expanded={isBubbleOpen} aria-controls={isBubbleOpen ? panelId : undefined} aria-describedby={`${panelId}-drag`}
      {...dragHandlers} onContextMenu={(event) => event.preventDefault()}
      onClick={(event) => { if (!consumeDragClick(event)) isBubbleOpen ? close() : dispatch({ type: 'OPEN', pathname: location.pathname }) }} className="assistant-trigger">
      <img src={rightMascot} data-image-dock="right" alt="" width="1254" height="1254" className="assistant-trigger-image" draggable="false" />
      <img src={leftMascot} data-image-dock="left" alt="" width="1254" height="1254" className="assistant-trigger-image" draggable="false" />
    </button>
    <button type="button" onClick={hide} aria-label="AI 기능 도우미 숨기기" className="assistant-hide"><X size={12} strokeWidth={2.5} aria-hidden="true" /></button>
    <span id={`${panelId}-drag`} className="sr-only">드래그해서 위아래와 좌우 가장자리로 이동할 수 있어요. 방향키로도 위치를 조절할 수 있어요.</span>
  </div>
}
