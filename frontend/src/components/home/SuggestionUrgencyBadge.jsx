import { HOME_SEVERITIES } from '@/utils/home'

/** 서버 긴급도와 안내·조회 상태를 같은 크기의 배지로 표시한다. */
export default function SuggestionUrgencyBadge({ urgency, label }) {
  const severity = HOME_SEVERITIES[urgency?.toLowerCase()]
  return <span className={`inline-flex h-5 shrink-0 items-center whitespace-nowrap rounded-full px-2 py-1 text-[12px] leading-none font-bold ${severity?.filter ?? 'bg-surface-muted text-ink-sub'}`}>
    {severity?.label ?? label ?? (urgency || '단계 미확인')}
  </span>
}
