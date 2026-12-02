import { HeaderNotifications } from '@/components/home/HomeNotifications'
import HomeDate from '@/features/home/components/HomeDate'
import { homeSectionError } from '@/features/home/homeModel'
import { useHome, useHomeScope } from '@/features/home/queries'

/** 모든 주요 탭이 홈과 같은 조회 캐시·날짜·날씨·알림을 사용한다. */
export default function HeaderContext() {
  const scope = useHomeScope()
  const home = useHome()
  const data = home.isError ? null : home.data
  const weather = data?.weather?.available ? data.weather.data : null
  const ready = Boolean(scope.memberId && scope.storeId)
  const error = !ready ? '매장을 먼저 선택해 주세요.'
    : home.isError ? home.error.message
      : data && !weather?.forecast ? homeSectionError(data.weather, '날씨 예보를 확인하지 못했어요.') : null

  return <>
    <HomeDate weather={weather} pending={ready && (home.isPending || (home.isFetching && Boolean(error)))} error={error} onRetry={ready ? () => home.refetch() : undefined} />
    <HeaderNotifications />
  </>
}
