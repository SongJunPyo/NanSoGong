import { useEffect, useRef, useState } from 'react'
import { AgentSteps } from '@/components/ui/agent-steps'
import AiThinking from '@/components/common/AiThinking'

/**
 * AI 분석 진행 표시 — 홈 날씨 분석(WeatherAnalysis)과 같은 모양: 생각 중 표시 + 'n / 4 단계' + 진행 막대 + 단계 목록
 *   단계를 하나씩 끝내고 모두 끝나면 onDone() 을 한 번 부른다. 결과는 부른 쪽이 그린다
 *   TODO 실제 서비스: 서버가 주는 진행 단계 상태로 바꾼다 (목업은 타이머로 진행)
 * @param title  '메뉴를 분석하고 있어요' 처럼 지금 하는 일
 * @param steps  [{ label, detail }] — 보통 4단계
 * @param state  thinking-orbs 모양 (solving · searching · composing · working …)
 */
export default function AiAnalysis({ title, steps, state = 'solving', tick = 750, onDone }) {
  const [step, setStep] = useState(0)
  const done = step >= steps.length
  const finished = useRef(false)

  useEffect(() => {
    if (done) {
      if (!finished.current) {
        finished.current = true
        onDone?.()
      }
      return undefined
    }
    const t = setTimeout(() => setStep((s) => s + 1), tick)
    return () => clearTimeout(t)
  }, [step, done, tick, onDone])

  if (done) return null
  const view = steps.map((s, i) => ({
    label: s.label,
    status: i < step ? 'done' : i === step ? 'active' : 'pending',
    detail: i <= step ? s.detail : undefined,
  }))
  return (
    <div className="flex flex-col gap-4" aria-live="polite">
      <div className="flex flex-col items-center gap-2 rounded-card bg-woori-tint px-4 py-6 text-center">
        <AiThinking state={state} label={title} />
        <p className="text-h2 font-bold text-ink">{title}</p>
        <p className="text-label text-ink-sub">
          {step + 1} / {steps.length} 단계 · {steps[step].label}
        </p>
        <div className="mt-1 h-1.5 w-full max-w-[260px] overflow-hidden rounded-full bg-white">
          <div className="h-full rounded-full bg-woori-blue transition-[width] duration-500" style={{ width: `${(step / steps.length) * 100}%` }} />
        </div>
      </div>
      <div className="rounded-card border border-line p-4">
        <AgentSteps steps={view} label={`${title} 단계`} />
      </div>
    </div>
  )
}
