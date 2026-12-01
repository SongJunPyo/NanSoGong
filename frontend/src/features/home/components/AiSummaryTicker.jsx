import { useEffect, useState } from 'react'

// ⚠️ 임의로 정한 값: 문장 하나를 보여 주는 시간 (10초). 읽기 느린 사람도 한 문장은 다 읽을 수 있는 길이
const ROTATE_MS = 10000

/**
 * 홈 AI 요약 한 줄 — 몇 초마다 다음 문장으로 바뀐다 (PC · 휴대폰 모두)
 *   - 마우스를 올리거나 키보드로 들어오면 멈춘다 (읽는 도중에 바뀌지 않게)
 *   - 바뀔 때마다 화면 읽기 프로그램이 읽지 않게 aria-live="off" (계속 끼어들면 방해)
 *   - 움직임 줄이기 설정이면 animate-fade-in 이 꺼진다 (styles/feedback.css)
 * @param messages 돌아가며 보여 줄 문장들
 */
export default function AiSummaryTicker({ messages, className = '' }) {
  const [index, setIndex] = useState(0)
  const [paused, setPaused] = useState(false)
  const count = messages.length

  useEffect(() => {
    if (paused || count < 2) return
    const timer = setInterval(() => setIndex((i) => (i + 1) % count), ROTATE_MS)
    return () => clearInterval(timer)
  }, [paused, count])

  if (!count) return null
  return (
    <p
      aria-live="off"
      tabIndex={count > 1 ? 0 : undefined}
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocus={() => setPaused(true)}
      onBlur={() => setPaused(false)}
      className={`rounded-sm focus-visible:outline-2 focus-visible:outline-woori-blue ${className}`}
    >
      <span key={index % count} className="animate-fade-in inline-block">
        {messages[index % count]}
      </span>
    </p>
  )
}
