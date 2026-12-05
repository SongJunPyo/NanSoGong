import { useRef, useState } from 'react'
import { useLocation } from 'react-router-dom'
import { HeaderNotifications } from '@/components/home/HomeNotifications'
import HeaderDate from '@/components/common/HeaderDate'
import { useStoreWeather } from '@/hooks/useStoreWeather'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { Sheet } from '@/components/ui/sheet'
import WeatherAnalysis from '@/features/weather/components/WeatherAnalysis'

/** 모든 주요 탭이 같은 날짜·날씨·알림을 사용하며 날씨는 홈 통합 조회와 독립된다. */
export default function HeaderContext() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const sessionEpoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  const { pathname } = useLocation()
  return <>
    <StoreHeaderWeather key={`${memberId}:${sessionEpoch}:${storeId}:${pathname}`} ready={Boolean(memberId && storeId)} />
    <HeaderNotifications />
  </>
}

function StoreHeaderWeather({ ready }) {
  const query = useStoreWeather()
  const [open, setOpen] = useState(false)
  const trigger = useRef(null)
  const openWeather = (event) => { trigger.current = event.currentTarget; setOpen(true) }
  const changeOpen = (next) => {
    setOpen(next)
    if (!next) requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true }))
  }
  const weather = query.isError ? null : query.data
  const error = !ready ? '매장을 먼저 선택해 주세요.'
    : query.isError ? query.error.message
      : !query.isPending && !weather?.forecast ? '날씨 예보를 확인하지 못했어요.' : null

  return <>
    <span id="ai-weather-analysis" tabIndex={-1} className="scroll-mt-4 rounded-lg outline-none"><HeaderDate weather={weather} pending={ready && (query.isPending || (query.isFetching && Boolean(error)))} error={error} onRetry={ready ? () => query.refetch() : undefined} onWeatherOpen={ready ? openWeather : undefined} weatherOpen={open} /></span>
    <Sheet open={open} onOpenChange={changeOpen} title="AI 날씨 분석" description="매장 주소 기준 · 기상청 예보와 날씨별 수요 참고">
      {open && <>
        {error && <div role="alert" className="mb-3 rounded-input bg-surface-muted p-3 text-caption text-ink-sub">{error}<button type="button" onClick={() => query.refetch()} disabled={query.isFetching} className="ml-2 min-h-11 cursor-pointer font-bold text-woori-deep disabled:opacity-50">{query.isFetching ? '조회 중…' : '날씨 다시 조회'}</button></div>}
        <WeatherAnalysis onNavigate={() => setOpen(false)} />
      </>}
    </Sheet>
  </>
}
