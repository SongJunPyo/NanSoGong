import { ThinkingOrb } from 'thinking-orbs'

/**
 * AI 생각 중 표시 — AI 가 실제로 일하는 동안에만 쓴다 (분석 · 검색 · 추천 만들기 · 대신 주문)
 *   점으로 된 구가 움직이는 애니메이션: thinking-orbs (MIT © Jakub Antalik, https://github.com/Jakubantalik/thinking-orbs)
 *   - 움직임 줄이기 설정이면 멈춘 한 장면만 보여 주고, 화면 밖으로 스크롤되면 저절로 멈춘다 (라이브러리 기능)
 *   - 화면은 밝은 배경이라 theme="light"(어두운 점)로 고정한다
 * @param state 하는 일에 맞는 모양 — working(일하는 중) · searching(찾는 중) · solving(분석) · composing(만드는 중) 등
 * @param size  64(크게, 화면 가운데) | 20(작게, 글자 옆). 라이브러리 설정값은 64 · 20 뿐이라(다른 값이면 오류로 화면이 깨진다)
 *              그 밖의 크기(48 · 56 등)는 가까운 설정값으로 그리고 보이는 크기만 줄인다
 * @param label 화면 읽기 프로그램이 읽는 문장. showLabel 이면 화면에도 글자로 보여 준다
 */
export default function AiThinking({ state = 'working', size = 64, label = 'AI가 생각하고 있어요', showLabel = false, className = '' }) {
  const preset = size <= 32 ? 20 : 64
  return (
    <span role="status" className={`inline-flex items-center gap-2 ${size === 20 ? '' : 'flex-col'} ${className}`}>
      <ThinkingOrb state={state} size={preset} theme="light" aria-hidden="true" style={{ width: size, height: size }} />
      {showLabel ? <span className="text-label text-ink-sub">{label}</span> : <span className="sr-only">{label}</span>}
    </span>
  )
}
