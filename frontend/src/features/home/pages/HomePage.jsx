import { useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { RefreshCw } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import HomeBriefing from '@/components/home/HomeBriefing'
import HomeCalendar from '@/components/home/HomeCalendar'
import StoreLine from '@/features/home/components/StoreLine'
import { useHome, useHomeAnalysis, useHomeBriefing, useHomeScope } from '@/features/home/queries'
import HomeSalesCard from '@/components/home/HomeSalesCard'

/** 회원·세션·매장 변경 시 페이지·캘린더·펼친 상태까지 새로 시작한다. */
export default function HomePage() {
  const scope = useHomeScope()
  return <HomeContent key={`${scope.memberId}:${scope.sessionEpoch}:${scope.storeId}`} scope={scope} />
}

function HomeContent({ scope }) {
  const client = useQueryClient()
  const [refreshing, setRefreshing] = useState(false)
  const [refreshMessage, setRefreshMessage] = useState('')
  const home = useHome()
  const [inventoryPage, setInventoryPage] = useState(0)
  const [receivingPage, setReceivingPage] = useState(0)
  const briefing = useHomeBriefing({ inventoryPage, inventorySize: 5, receivingPage, receivingSize: 5 })
  // 저장된 할 일은 조회만 하고, AI 운영 분석 버튼을 눌렀을 때 시작한다.
  const analysis = useHomeAnalysis(briefing)
  const canRead = Boolean(scope.memberId && scope.storeId)
  const refresh = async () => {
    if (refreshing) return
    setRefreshing(true)
    setRefreshMessage('홈 정보를 새로고침하고 있어요.')
    try {
      const targets = client.getQueryCache().findAll({ predicate: ({ queryKey: key }) =>
        (key[0] === 'home' && key[1] !== 'analysis-job' && key[2] === scope.memberId && key[3] === scope.sessionEpoch && key[4] === scope.storeId)
        || (key[0] === 'weather' && key[2] === scope.storeId && key[3] === scope.memberId && key[4] === scope.sessionEpoch),
      })
      const results = await Promise.allSettled(targets.map((query) => client.invalidateQueries({ queryKey: query.queryKey, exact: true, refetchType: 'active' }, { throwOnError: true })))
      setRefreshMessage(results.some((result) => result.status === 'rejected') ? '일부 정보를 불러오지 못했어요. 각 영역의 안내를 확인해 주세요.' : '홈 정보 조회를 마쳤어요.')
    } finally { setRefreshing(false) }
  }

  return <Screen title="홈" back={false} settings tab wide compact>
    {!canRead ? <p className="rounded-card border border-line p-5 text-label text-ink-sub">{scope.memberId ? '매장을 먼저 선택해 주세요.' : '로그인 후 홈 정보를 확인할 수 있어요.'}</p>
      : <>
        <div className="flex min-w-0 items-start justify-between gap-3">
          <StoreLine />
          <button type="button" onClick={refresh} disabled={refreshing} aria-label="홈 전체 새로고침" className="inline-flex min-h-11 shrink-0 items-center gap-1.5 rounded-xl border border-line bg-white px-3 text-caption font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50"><RefreshCw size={15} aria-hidden="true" className={refreshing ? 'animate-spin' : ''} />새로고침</button>
        </div>
        <p role="status" className="sr-only">{refreshMessage}</p>
        <div className="grid min-w-0 items-start gap-4 sm:gap-5 md:grid-cols-2">
          <HomeSalesCard home={home} />
          <div id="ai-operations" tabIndex={-1} className="min-w-0 scroll-mt-28 outline-none md:col-start-1 md:row-span-2 md:row-start-1"><HomeBriefing query={briefing} analysis={analysis} onInventoryPage={setInventoryPage} onReceivingPage={setReceivingPage} /></div>
          <div className="min-w-0 md:col-start-2 md:row-start-2"><HomeCalendar /></div>
        </div>
      </>}
  </Screen>
}
