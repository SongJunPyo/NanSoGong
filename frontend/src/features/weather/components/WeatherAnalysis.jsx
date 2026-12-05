import { useEffect, useState } from 'react'
import { RotateCw } from 'lucide-react'
import { useDemandByWeather, useWeatherNow, useWeekForecast } from '@/features/weather/queries'
import { weatherSummary } from '@/utils/weather'
import WeatherDetail from '@/features/weather/components/WeatherDetail'
import { AgentSteps } from '@/components/ui/agent-steps'
import AiThinking from '@/components/common/AiThinking'

const DEMO_NOTICE = '날씨별 수요·운영 제안은 시연 예시예요. 실제 AI 분석 결과가 아니에요.'
const TICK = 750 // 목업에서 분석 단계 하나가 끝나는 시간 (ms)
const seoulTime = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })

/**
 * AI 수요 예측 분석 — 단계별로 무엇을 보고 있는지 보여 준 뒤 결과(WeatherDetail)를 띄운다
 * TODO 실제 서비스: 분석 요청 → 단계 상태를 받아 표시 (목업은 타이머로 진행)
 */
export default function WeatherAnalysis({ onNavigate }) {
  // 1단계는 백엔드 날씨 API(기상청, 지금과 가장 가까운 시각). 날씨별 판매 차이(2 · 3단계)는 아직 시연 값
  const weather = useWeatherNow()
  // 예보는 진행 중 미리 읽되 결과 화면에서만 표시한다.
  useWeekForecast()
  const { w } = weather
  const { data: d } = useDemandByWeather()
  const [step, setStep] = useState(0)
  const [run, setRun] = useState(0) // 시연을 다시 볼 때마다 처음부터
  const [finishedAt, setFinishedAt] = useState(null)

  const STEPS = [
    { label: '기상청 예보 불러오기', detail: w ? `매장 주소 기준 · ${weatherSummary(w)}` : weather.isError ? '날씨를 불러오지 못했어요. 아래 수요는 시연 예시예요' : '기상청 예보를 불러오고 있어요' },
    { label: '날씨별 판매 예시 살펴보기', detail: `맑은 날 하루 ${d.sunny}건 · 비 오는 날 ${d.rainy}건` },
    { label: '메뉴별 수요 예시', detail: `비 오는 날 따뜻한 음료 ${d.warmMore}잔 더 · 아이스 ${d.icedLess}잔 덜` },
    { label: '발주 · 쿠폰 제안 예시', detail: '시연 제안 3건' },
  ]
  const done = step >= STEPS.length

  useEffect(() => {
    if (step >= STEPS.length) return undefined
    const t = setTimeout(() => {
      if (step === STEPS.length - 1) setFinishedAt(seoulTime.format(new Date()))
      setStep((s) => s + 1)
    }, TICK)
    return () => clearTimeout(t)
  }, [step, run, STEPS.length])

  const restart = () => {
    setFinishedAt(null)
    setStep(0)
    setRun((r) => r + 1)
  }

  const steps = STEPS.map((s, i) => ({
    label: s.label,
    status: i < step ? 'done' : i === step ? 'active' : 'pending',
    detail: i <= step ? s.detail : undefined,
  }))

  if (!done)
    return (
      <div className="flex flex-col gap-4 pb-4" aria-live="polite">
        <p className="rounded-input bg-surface-muted p-3 text-caption text-ink-sub">{DEMO_NOTICE}</p>
        <div className="flex flex-col items-center gap-2 rounded-card bg-woori-tint px-4 py-6 text-center">
          <AiThinking state="solving" label="날씨별 수요 시연을 보여드려요" />
          <p className="text-h2 font-bold text-ink">날씨별 수요 시연을 보여드려요</p>
          <p className="text-label text-ink-sub">
            {step + 1} / {STEPS.length} 단계 · {STEPS[step].label}
          </p>
          <div className="mt-1 h-1.5 w-full max-w-[260px] overflow-hidden rounded-full bg-white">
            <div className="h-full rounded-full bg-woori-blue transition-[width] duration-500" style={{ width: `${(step / STEPS.length) * 100}%` }} />
          </div>
        </div>
        <details key={run} className="rounded-card border border-line p-4 text-caption text-ink-sub">
          <summary className="min-h-8 cursor-pointer">진행 상황 더보기</summary>
          <AgentSteps steps={steps} label="시연 단계" />
        </details>
      </div>
    )

  return (
    <div className="flex flex-col gap-4 pb-4">
      <div className="flex flex-col gap-3 rounded-card border border-line p-4">
        <div className="flex items-center gap-2">
          <p className="text-label font-bold text-ink">날씨별 수요 시연 결과</p>
          <span className="text-caption text-ink-mute">시연 표시 {finishedAt}</span>
          <button
            type="button"
            onClick={restart}
            className="ml-auto inline-flex items-center gap-1 rounded-md px-2 py-1 text-caption font-bold text-woori-blue hover:bg-woori-tint"
          >
            <RotateCw size={14} aria-hidden="true" />
            시연 다시 보기
          </button>
        </div>
        <details className="text-caption text-ink-sub">
          <summary className="min-h-8 cursor-pointer">진행 상황 더보기</summary>
          <AgentSteps steps={steps} stagger={0} label="시연에서 살펴본 내용" />
        </details>
      </div>
      <WeatherDetail onNavigate={onNavigate} />
    </div>
  )
}
