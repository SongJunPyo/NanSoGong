import { useEffect, useId, useReducer, useRef } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { ArrowRight, BarChart3, ChefHat, ClipboardList, Sparkles, Ticket, X } from 'lucide-react'
import mascot from '@/assets/ai-assistant-mascot.png'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { AI_FEATURES, assistantFeature, assistantReducer, initialAssistantState } from './assistantModel'
import useAssistantPosition from './useAssistantPosition'
import './assistant.css'

const ICONS = { ORDER: ClipboardList, MENU: ChefHat, SALES: BarChart3, OPERATIONS: Sparkles, BENEFITS: Ticket }

/** 실행 버튼이 아닌 탐색 도우미. 추천 생성·승인·유료 분석은 목적지의 기존 버튼에서만 한다. */
export default function AiFeatureAssistant() {
  const location = useLocation()
  const navigate = useNavigate()
  const isAssistantEnabled = useAiAssistantStore((state) => state.isAssistantEnabled)
  const [view, dispatch] = useReducer(assistantReducer, location, initialAssistantState)
  const { isBubbleOpen, activeGuidedFeature, mode, guidedArrivalKey } = view
  const trigger = useRef(null)
  const pickerHeading = useRef(null)
  const enabledBefore = useRef(isAssistantEnabled)
  const panelId = useId()
  const currentFeature = assistantFeature(activeGuidedFeature)
  const dragHelpId = useId()
  const movement = useAssistantPosition(isBubbleOpen, () => dispatch({ type: 'CLOSE' }), isAssistantEnabled)
  const { root, bubble } = movement

  useEffect(() => {
    dispatch({ type: 'ARRIVE', key: location.key, pathname: location.pathname, guidedTarget: location.state?.guidedTarget })
  }, [location.key, location.pathname, location.state?.guidedTarget])

  useEffect(() => {
    if (enabledBefore.current === isAssistantEnabled) return
    enabledBefore.current = isAssistantEnabled
    dispatch({ type: 'ENABLED', enabled: isAssistantEnabled, pathname: location.pathname })
  }, [isAssistantEnabled, location.pathname])

  useEffect(() => {
    if (!isAssistantEnabled || !isBubbleOpen) return
    const outside = (event) => { if (!root.current?.contains(event.target)) dispatch({ type: 'CLOSE' }) }
    const escape = (event) => {
      // 기존 상세 창이 열렸다면 그 창의 Escape 동작을 우선한다.
      if (event.key !== 'Escape' || document.querySelector('[aria-modal="true"]')) return
      dispatch({ type: 'CLOSE' })
      if (root.current?.contains(document.activeElement)) trigger.current?.focus({ preventScroll: true })
    }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('keydown', escape)
    return () => { document.removeEventListener('pointerdown', outside); document.removeEventListener('keydown', escape) }
  }, [isAssistantEnabled, isBubbleOpen, root])

  useEffect(() => {
    if (isBubbleOpen && mode === 'picker') {
      pickerHeading.current?.focus({ preventScroll: true })
    }
  }, [isBubbleOpen, mode])

  useEffect(() => {
    const directGuidance = mode === 'guidance' && (currentFeature?.id === 'BENEFITS' || currentFeature?.id === 'SALES')
    if (!isAssistantEnabled || !isBubbleOpen || !currentFeature || (guidedArrivalKey !== location.key && !directGuidance)) return
    let highlighted, timer
    const clear = () => { highlighted?.classList.remove('assistant-guided-target'); clearTimeout(timer) }
    const focusTarget = () => {
      const area = document.getElementById(currentFeature.anchor)
      if (!area) return false
      const target = area.querySelector('.assistant-action') ?? area
      if (target.disabled || target.getAttribute('aria-disabled') === 'true') return false
      target.scrollIntoView({ block: 'center', behavior: 'instant' })
      target.focus({ preventScroll: true })
      highlighted = target
      target.classList.add('assistant-guided-target')
      target.addEventListener('click', clear, { once: true })
      timer = setTimeout(clear, 6000)
      return true
    }
    // 지연 로딩 후 버튼이 활성화되는 순간에도 실제 버튼만 안내하며 실행하지 않는다.
    const observer = new MutationObserver(() => { if (focusTarget()) observer.disconnect() })
    if (!focusTarget()) observer.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['disabled', 'aria-disabled'] })
    return () => { observer.disconnect(); clear(); highlighted?.removeEventListener('click', clear) }
  }, [isAssistantEnabled, isBubbleOpen, currentFeature, guidedArrivalKey, location.key, mode])

  const close = () => { dispatch({ type: 'CLOSE' }); trigger.current?.focus({ preventScroll: true }) }
  const choose = (feature) => {
    dispatch({ type: 'SELECT', featureId: feature.id })
    navigate(feature.to, { state: { guidedTarget: feature.id } })
  }

  if (!isAssistantEnabled) return null
  return <div ref={root} style={movement.style} className={`ai-feature-assistant ${movement.dragging ? 'is-dragging' : ''}`}>
    {isBubbleOpen && <section ref={bubble} id={panelId} aria-label="AI 기능 도우미 안내" className={`assistant-bubble ${mode === 'picker' ? 'assistant-picker' : ''}`}>
      <div className="flex items-center justify-between gap-2 border-b border-line pb-2">
        <span className="flex items-center gap-1.5 text-[11px] font-bold tracking-wide text-woori-deep"><Sparkles size={13} aria-hidden="true" />AI 기능 도우미</span>
        <button type="button" onClick={close} aria-label="AI 도우미 말풍선 닫기" className="assistant-close"><X size={16} aria-hidden="true" /></button>
      </div>
      {mode === 'picker' ? <>
        <h2 ref={pickerHeading} tabIndex={-1} className="pt-3 text-[14px] leading-relaxed font-bold text-ink outline-none">어떤 AI 기능이 필요하신가요?</h2>
        <ul className="assistant-feature-list mt-2">
          {AI_FEATURES.map((feature) => {
            const Icon = ICONS[feature.id]
            return <li key={feature.id}><button type="button" onClick={() => choose(feature)} className="assistant-feature">
              <Icon size={17} className="mt-0.5 shrink-0 text-woori-deep" aria-hidden="true" />
              <span className="min-w-0 flex-1"><strong className="block text-[13px] font-bold">{feature.label}</strong><span className="mt-1 block text-[11px] leading-relaxed text-ink-sub">{feature.description}</span></span>
              <ArrowRight size={13} className="mt-0.5 shrink-0 text-ink-mute" aria-hidden="true" />
            </button></li>
          })}
        </ul>
      </> : mode === 'welcome' ? <button type="button" onClick={() => dispatch({ type: 'PICKER' })} className="assistant-welcome">
        <span>사장님, 오늘 필요한<br />AI 기능을 골라보세요!</span><span className="mt-2 flex items-center gap-1 text-[11px] font-bold text-woori-deep">기능 고르기<ArrowRight size={13} aria-hidden="true" /></span>
      </button> : <>
        <p className="mt-3 text-[12px] font-bold text-woori-deep">{currentFeature?.label}</p>
        <p role="status" className="mt-1 text-[13px] leading-relaxed text-ink">{currentFeature?.guidance}</p>
        {currentFeature && location.pathname !== currentFeature.to.split('#')[0] && <button type="button" className="mt-2 min-h-11 text-left text-[12px] font-bold text-woori-deep" onClick={() => choose(currentFeature)}>{currentFeature.label} 화면으로 가기 ›</button>}
        <button type="button" className="mt-2 min-h-11 text-[11px] font-bold text-woori-deep" onClick={() => dispatch({ type: 'PICKER' })}>다른 AI 기능 고르기 ›</button>
      </>}
    </section>}
    <span id={dragHelpId} className="sr-only">드래그하거나 Alt와 방향키로 위치를 옮길 수 있어요.</span>
    <button ref={trigger} type="button" {...movement.events} aria-describedby={movement.canMove ? dragHelpId : undefined} title={movement.canMove ? '드래그해서 원하는 위치로 옮겨보세요' : undefined} aria-label={isBubbleOpen && mode !== 'welcome' ? 'AI 기능 도우미 접기' : 'AI 기능 도우미 열기'} aria-expanded={isBubbleOpen} aria-controls={isBubbleOpen ? panelId : undefined}
      onClick={() => { if (movement.consumeDragClick()) return; isBubbleOpen ? mode === 'welcome' ? dispatch({ type: 'PICKER' }) : close() : dispatch({ type: 'OPEN', pathname: location.pathname }) }} className="assistant-mascot">
      <span className="assistant-mascot-picture"><img src={mascot} alt="" width="1200" height="896" className="assistant-mascot-image" draggable="false" /></span>
      <span className="assistant-mascot-label">AI 도우미</span>
    </button>
  </div>
}
