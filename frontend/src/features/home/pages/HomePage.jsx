import { useState } from 'react'
import { Link } from 'react-router-dom'
import { RefreshCw } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import HomeBriefing from '@/components/home/HomeBriefing'
import HomeCalendar from '@/components/home/HomeCalendar'
import { won } from '@/lib/format'
import StoreLine from '@/features/home/components/StoreLine'
import StoreSwitcher from '@/features/home/components/StoreSwitcher'
import HomeDate from '@/features/home/components/HomeDate'
import AiSummaryTicker from '@/features/home/components/AiSummaryTicker'
import { HeaderNotifications } from '@/components/home/HomeNotifications'
import { useAiSummary, useHome, useHomeBriefing, useHomeEvents } from '@/features/home/queries'
import { useDeliveries, useOrderRecommendation } from '@/features/purchase/queries'
import { isRecPathDone, pendingRecItems } from '@/features/purchase/approval'
import { toast } from '@/components/ui/toast'
import { Modal } from '@/components/ui/modal'
import { useStoreSelection } from '@/store/useStoreSelection'

const readDismissed = (key) => {
  try { return JSON.parse(sessionStorage.getItem(key)) ?? [] } catch { return [] }
}
import { CoachMark } from '@/components/ui/coach-mark'

// 첫 로그인 안내 — 이 기기에서 처음 홈을 열 때 한 번만 (localStorage 에 본 기록만 남긴다)
const COACH_STEPS = [
  { target: 'home-approvals', title: '할 일', body: '승인 · 입고 확인처럼 사장님이 할 일을 급한 것부터 모아 보여 드려요.' },
  { target: 'home-sales', title: '오늘 매출', body: 'POS 매출을 실시간으로 모아 보여 드려요.' },
  { target: 'home-calendar', title: '운영 캘린더', body: '입고 · 프로모션 · 휴무 일정을 한눈에 볼 수 있어요.' },
]

/**
 * 11 홈 (UF-05) — HCI 배치: 할 일(행동) → 오늘 매출(정보) → 캘린더(계획)
 *   휴대폰에서는 위에서부터 이 순서, PC에서는 왼쪽 할 일 · 오른쪽 매출 + 캘린더
 */
export default function HomePage() {
  const home = useHome()
  const { data } = home
  const [refreshing, setRefreshing] = useState(false)
  // 오늘 매출 새로고침 — 목업은 바로 끝나서 최소 0.6초는 도는 모습을 보여 준다
  const refreshSales = async () => {
    setRefreshing(true)
    try {
      // refetch 는 실패해도 throw 하지 않고 결과에 error 를 담아 돌려준다 → 결과를 보고 알림을 고른다
      const [result] = await Promise.all([home.refetch(), new Promise((resolve) => setTimeout(resolve, 600))])
      if (result.isError) toast(`오늘 매출을 불러오지 못했어요. ${result.error?.message ?? ''}`.trim(), { tone: 'error', undo: refreshSales, undoLabel: '다시 시도' })
      else toast('오늘 매출을 새로 불러왔어요')
    } finally {
      setRefreshing(false)
    }
  }
  const updatedAt = new Date(home.dataUpdatedAt) // initialData 를 넣은 시각부터 시작
  const updatedText = `${String(updatedAt.getHours()).padStart(2, '0')}:${String(updatedAt.getMinutes()).padStart(2, '0')} 기준`
  const briefing = useHomeBriefing()
  const { data: aiSummary } = useAiSummary()
  const calendar = useHomeEvents()
  // 발주 자금 부족은 따로 띄우지 않고 '주의' 할 일 카드로 (경고를 한곳에 모은다)
  const fund = data.orderFund && data.orderFund.planned > data.orderFund.balance ? data.orderFund : null
  // 발주 · 입고를 처리하면 홈의 할 일도 바로 사라지게 (처리했는데 홈에 그대로 남지 않게)
  //   발주 추천은 품목마다 따로 본다: 원두만 승인했으면 '우유 부족' 카드는 그대로 남는다
  const { data: recommendation } = useOrderRecommendation()
  const { data: deliveries } = useDeliveries()
  const isRecommendation = (to) => to.startsWith('/orders/recommendation')
  const recDone = (to) => isRecommendation(to) && isRecPathDone(to, recommendation)
  const recLeft = pendingRecItems(recommendation)
  const approvals = data.approvals.flatMap((a) => {
    if (recDone(a.to)) return []
    if (isRecommendation(a.to) && recommendation.approvedIds.length) {
      // 일부만 승인했으면 남은 품목 수 · 금액으로 (배송비 포함, 발주 추천 화면 총액과 같은 계산)
      const shipping = Number(String(recommendation.shipping).replace(/[^\d]/g, '')) || 0
      return [{ ...a, value: `${recLeft.length}개 품목 ${won(recLeft.reduce((sum, it) => sum + it.price, 0) + shipping)}원` }]
    }
    if (a.to === '/receiving' && deliveries) return deliveries.length ? [{ ...a, value: `${deliveries.length}개 품목` }] : []
    return [a]
  })
  const todo = [
    ...(briefing.data ?? []).filter((task) => !recDone(task.to)),
    ...(fund
      ? [{
          id: 'order-fund', severity: 'warning', tag: '자금', createdAt: '2026-11-24T09:25:00+09:00', to: '/sales/cashflow',
          title: '이번 주 발주 자금이 부족해요',
          headline: `발주 예정 ${won(fund.planned)}원 · 통장 잔액 ${won(fund.balance)}원`,
          description: `발주 전에 통장에 ${won(fund.planned - fund.balance)}원이 더 필요해요.`,
          actionLabel: '입출금 보기',
        }]
      : []),
  ]
  // 제목의 '할 일 N건'과 같은 수 = 할 일 카드 + 카드에 없는 확인 대기
  const pathOf = (to) => to.split(/[?#]/)[0]
  // 사장님이 지운 할 일 — 카드를 밀거나 [이 할 일 지우기]를 누르면 확인 창으로 한 번 더 묻고 지운다
  //   이 탭을 닫기 전까지 매장별로 기억한다 (sessionStorage). 새 할 일이 오면 따로 보인다
  const storeId = useStoreSelection((st) => st.storeId)
  const dismissKey = `nansogong-home-dismissed:${storeId}`
  const [dismissed, setDismissed] = useState(() => readDismissed(dismissKey))
  const [confirmTask, setConfirmTask] = useState(null) // 지울지 묻는 중인 할 일
  const saveDismissed = (ids) => {
    setDismissed(ids)
    try { sessionStorage.setItem(dismissKey, JSON.stringify(ids)) } catch { /* 저장을 막아 두면 이 화면에서만 지운다 */ }
  }
  const dismissConfirmed = () => {
    const before = dismissed
    saveDismissed([...before, confirmTask.id])
    setConfirmTask(null)
    toast('할 일을 지웠어요', { undo: () => saveDismissed(before) })
  }
  const visibleTodo = todo.filter((t) => !dismissed.includes(t.id))
  const taskCount = visibleTodo.length + approvals.filter((a) => !todo.some((t) => pathOf(t.to) === pathOf(a.to))).length

  return (
    <Screen title="오늘의 매장 운영" eyebrow={<StoreSwitcher />} headerActions={<><HomeDate /><HeaderNotifications /></>} back={false} settings tab wide compact fit>
      <StoreLine />
      {/* AI 요약 — 휴대폰에서도 보인다 (글자를 조금 줄여 한두 줄로) */}
      {/* 10초마다 다음 문장으로 (AiSummaryTicker) */}
      <AiSummaryTicker
        className="-mt-2 max-w-full text-caption text-[#4B5563] md:w-fit md:text-label"
        messages={[
          `밤사이 ${aiSummary.inventoryChecked}개 품목을 점검해 할 일 ${taskCount}건을 골라 뒀어요.`,
          `판매처 ${aiSummary.priceCompared}곳의 가격을 비교해 발주안 ${aiSummary.orderDrafts}건을 만들어 뒀어요.`,
          `오늘 매출은 ${data.sales.diff.replace(' ↑', ' 늘었어요').replace(' ↓', ' 줄었어요')}.`,
          `AI가 대신한 일로 오늘 약 ${aiSummary.minutesSaved}분을 아꼈어요 (추정).`,
        ]}
      />

      {/*
        앱: 매출(두 줄) → 할 일 → 캘린더 — 첫 화면에 "얼마 팔았나" + 긴급 버튼까지 들어오게
        PC: 왼쪽 할 일(두 칸 높이) · 오른쪽 매출 → 캘린더. 화면 높이에 꼭 맞추고(아래가 잘리지 않게) 할 일이 넘치면 왼쪽 칸 안에서만 스크롤
            화면이 아주 낮으면(640px 미만) 캘린더가 찌그러지지 않게 페이지 전체가 스크롤된다
      */}
      <div className="grid min-w-0 items-start gap-4 md:flex-1 md:gap-x-8 md:grid-cols-2 md:grid-rows-[auto_1fr] md:items-stretch lg:min-h-[640px]">
        {/*
          세 덩어리(우리 매장 현황 · 오늘 매출 · 운영 캘린더) 모두 '제목이 안에 든 상자'로 통일 —
          PC 에서 왼쪽 상자 위 · 아래 끝이 오른쪽 매출 카드 위 · 캘린더 아래 끝과 맞는다
          연한 파랑 카드: 진한 파랑은 '지금 눌러야 할 버튼'에만 쓴다 (매출은 보는 정보라 시선을 덜 끈다)
        */}
        <section data-coach="home-sales" aria-labelledby="home-sales-title" className="flex min-w-0 flex-col gap-1 rounded-card bg-woori-tint px-4 py-3.5 md:col-start-2 md:row-start-1 md:self-start md:p-4">
          <div className="flex items-center gap-2">
            <h2 id="home-sales-title" className="text-[13px] font-medium text-[#4B5563] md:text-h2 md:font-bold md:text-ink">오늘 매출</h2>
            <span className="num hidden text-label text-[#4B5563] md:inline">POS {updatedText}</span>
            <button
              type="button"
              onClick={refreshSales}
              disabled={refreshing}
              aria-label={refreshing ? '오늘 매출을 불러오는 중이에요' : '오늘 매출 새로고침'}
              className="-my-2 ml-auto inline-flex size-11 items-center justify-center rounded-lg text-[#4B5563] hover:bg-white/70 hover:text-ink focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-70 md:ml-0"
            >
              <RefreshCw size={18} aria-hidden="true" className={refreshing ? 'animate-spin' : ''} />
            </button>
            <Link to="/sales" className="-my-2 -mr-2 inline-flex min-h-11 items-center px-2 text-label font-bold text-woori-deep hover:underline md:ml-auto">
              더보기 ›
            </Link>
          </div>
          <div className="flex items-baseline gap-2">
            <p className="num text-[26px] leading-tight font-bold text-ink md:text-[32px] lg:text-[36px]">{won(data.sales.amount)}원</p>
            <span className="ml-auto text-caption font-bold text-woori-deep md:hidden">{data.sales.diff}</span>
          </div>
          <div className="flex flex-wrap gap-x-3 gap-y-1 text-caption">
            <span className="text-[#4B5563]">
              주문 {data.sales.orders}건<span className="md:hidden"> · POS {updatedText}</span>
            </span>
            <span className="ml-auto hidden font-bold text-woori-deep md:inline">{data.sales.diff}</span>
          </div>
        </section>

        <div className="flex min-w-0 flex-col md:col-start-1 md:row-span-2 md:row-start-1 lg:min-h-0">
          <HomeBriefing
            items={todo} approvals={approvals} dismissed={dismissed} onDismiss={setConfirmTask}
            isPending={briefing.isPending} error={briefing.error}
          />
        </div>

        <div className="flex min-w-0 flex-col md:col-start-2 md:row-start-2 lg:min-h-0">
          <HomeCalendar events={calendar.data ?? []} isPending={calendar.isPending} error={calendar.error} />
        </div>
      </div>
      <Modal
        open={Boolean(confirmTask)}
        onOpenChange={(open) => { if (!open) setConfirmTask(null) }}
        title="이 할 일을 지울까요?"
        description={confirmTask ? `'${confirmTask.title}' — 확인하셨으면 목록에서 지워요. 지운 뒤 잠깐 뜨는 알림에서 되돌릴 수 있어요.` : ''}
        confirmLabel="지우기"
        onConfirm={dismissConfirmed}
      />
      <CoachMark storageKey="home-first-v1" steps={COACH_STEPS} enabled={!briefing.isPending && !calendar.isPending} />

    </Screen>
  )
}
