import { useState } from 'react'
import { Bell } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import HomeBriefing from '@/components/home/HomeBriefing'
import HomeCalendar from '@/components/home/HomeCalendar'
import StoreLine from '@/features/home/components/StoreLine'
import StoreSwitcher from '@/features/home/components/StoreSwitcher'
import HomeDate from '@/features/home/components/HomeDate'
import { useHome, useHomeBriefing, useHomeScope } from '@/features/home/queries'
import HomeSalesCard from '@/components/home/HomeSalesCard'

/** 회원·세션·매장 변경 시 페이지·캘린더·펼친 상태까지 새로 시작한다. */
export default function HomePage() {
  const scope = useHomeScope()
  return <HomeContent key={`${scope.memberId}:${scope.sessionEpoch}:${scope.storeId}`} scope={scope} />
}

function HomeContent({ scope }) {
  const home = useHome()
  const [inventoryPage, setInventoryPage] = useState(0)
  const [receivingPage, setReceivingPage] = useState(0)
  const briefing = useHomeBriefing({ inventoryPage, inventorySize: 5, receivingPage, receivingSize: 5 })
  const data = home.isError ? null : home.data
  const weather = data?.weather.available ? data.weather.data : null
  const canRead = Boolean(scope.memberId && scope.storeId)

  return <Screen title="오늘의 매장 운영" eyebrow={<StoreSwitcher />} headerActions={<><HomeDate weather={weather} /><button type="button" disabled title="알림 기능은 연결 준비 중이에요" aria-label="알림 연결 준비 중" className="flex size-11 items-center justify-center text-ink-mute"><Bell size={22} /></button></>} back={false} settings tab wide compact>
    {!canRead ? <p className="rounded-card border border-line p-5 text-label text-ink-sub">{scope.memberId ? '매장을 먼저 선택해 주세요.' : '로그인 후 홈 정보를 확인할 수 있어요.'}</p>
      : <>
        <StoreLine />
        <div className="grid min-w-0 items-start gap-4 md:grid-cols-2 md:gap-x-8">
          <HomeSalesCard home={home} />
          <div className="min-w-0 md:col-start-1 md:row-span-2 md:row-start-1"><HomeBriefing query={briefing} onInventoryPage={setInventoryPage} onReceivingPage={setReceivingPage} /></div>
          <div className="min-w-0 md:col-start-2 md:row-start-2"><HomeCalendar /></div>
        </div>
      </>}
  </Screen>
}
