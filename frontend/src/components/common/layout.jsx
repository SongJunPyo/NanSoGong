import { useLayoutEffect, useRef } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { Ticket, ChevronLeft, Coffee, Home, Package, Settings, Wallet } from 'lucide-react'
import { HeaderNotifications } from '@/components/home/HomeNotifications'
import HeaderContext from '@/components/common/HeaderContext'
import StoreSwitcher from '@/components/common/StoreSwitcher'
import ScreenPullToRefresh from '@/components/common/ScreenPullToRefresh'
import { activeTabForPath, backTargetFor } from '@/utils/navigation'
import AiFeatureAssistant from '@/components/assistant/AiFeatureAssistant'
import AiJobAlerts from '@/components/assistant/AiJobAlerts'
import { useStoreScope } from '@/hooks/useStoreScope'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'

/** 헤더 오른쪽 아이콘 — 마우스를 올리면 살짝 커지고 아래에 이름이 뜬다 */
function HeaderIcon({ to, label, icon: Icon, count = 0, countLabel }) {
  return (
    <Link
      to={to}
      aria-label={count > 0 ? `${label}, ${countLabel} ${count}건` : label}
      className="group relative flex min-h-11 min-w-11 items-center justify-center gap-1 rounded-lg text-ink hover:bg-white/80 focus-visible:outline-2 focus-visible:outline-woori-blue lg:px-2"
    >
      <span className="relative flex">
        <Icon size={24} strokeWidth={1.8} aria-hidden="true" className="transition-transform duration-150 group-hover:scale-115 group-focus-visible:scale-115" />
        {/* 숫자 배지 — 알림 아이콘(HomeNotifications)과 같은 모양 */}
        {count > 0 && (
          <span aria-hidden="true" className="num absolute -top-2 -right-2.5 inline-flex h-[18px] min-w-[18px] items-center justify-center rounded-full bg-danger px-1 text-[11px] leading-none font-bold text-white ring-2 ring-white">
            {count > 9 ? '9+' : count}
          </span>
        )}
      </span>
      {/* PC: 아이콘만으로는 뜻을 알기 어려워 글자를 함께 (앱은 폭이 좁아 아이콘 + 아래 설명 풍선) */}
      <span aria-hidden="true" className="hidden text-label font-medium lg:inline">{label}</span>
      <span aria-hidden="true" className="pointer-events-none absolute lg:hidden top-full left-1/2 z-40 mt-1 -translate-x-1/2 whitespace-nowrap rounded-md bg-ink px-2 py-0.5 text-[11px] font-bold text-white opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100">
        {label}
      </span>
    </Link>
  )
}

/** 본문과 분리된 흰색 고정 헤더. */
export function Header({ title, showTitle = true, eyebrow, back = true, backTo, settings = false, actions }) {
  const navigate = useNavigate()
  const { key } = useLocation()
  const storeHeader = Boolean(!showTitle && eyebrow)
  // 화면 구조상 위 화면으로 간다. 지금 화면 기록을 위 화면으로 바꿔, 폰의 뒤로가기로 이 화면에 다시 오지 않게 한다
  const goBack = () => {
    const to = typeof backTo === 'function' ? backTo() : backTo ?? backTargetFor(key)
    if (to === -1) navigate(-1)
    else navigate(to, { replace: true })
  }
  const backButton = back && (
    <button type="button" aria-label="뒤로" onClick={goBack} className="-ml-1 p-1 text-ink">
      <ChevronLeft size={24} strokeWidth={2.2} />
    </button>
  )
  return (
    <header
      className="relative z-30 flex shrink-0 min-h-[60px] min-w-0 items-center gap-1 border-b border-line/60 bg-white px-5 py-2 sm:gap-2 sm:px-5 lg:border-b lg:border-woori-blue/10 lg:px-8"
    >
      {!storeHeader && backButton}
      <div className="flex min-w-0 flex-1 flex-col">
        {eyebrow && <div className="flex min-w-0 items-center gap-1">{storeHeader && backButton}<div className="min-w-0">{eyebrow}</div></div>}
        {showTitle && <h1 className="truncate text-[min(20px,5.1vw)] font-bold text-ink sm:text-[22px]">{title}</h1>}
      </div>
      {(actions || settings) && (
        <div className="relative ml-auto flex shrink-0 items-center gap-0 sm:gap-2">
          {/* 휴대폰은 아이콘 사이 간격을 0 으로 (아이콘마다 누르는 영역 44px 은 그대로) — 제목이 잘리지 않게 */}
          {actions}
          {settings && (
            <>
              <HeaderIcon to="/settings" label="설정" icon={Settings} />
            </>
          )}
        </div>
      )}
    </header>
  )
}

// also: 이 경로에서도 탭을 켠다 (같은 탭 묶음의 다른 화면)
const TABS = [
  { to: '/inventory', label: '재고', icon: Package, also: ['/orders', '/receiving'] },
  { to: '/menu', label: '메뉴', icon: Coffee },
  { to: '/', label: '홈', icon: Home, also: ['/home/calm'] },
  { to: '/finance', label: '금융', icon: Wallet, also: ['/sales'] },
  { to: '/benefits', label: '쿠폰', icon: Ticket, also: ['/promotions', '/sales/promotions'] },
]

const DESKTOP_TABS = [
  ...TABS.filter(({ to }) => to === '/'),
  ...TABS.filter(({ to }) => to !== '/'),
]

/** 하단 탭바 — Figma 'HF/TabBar' */
export function TabBar() {
  const { pathname } = useLocation()
  const active = activeTabForPath(TABS, pathname)
  return (
    <nav aria-label="모바일 주요 메뉴" className="relative z-30 grid shrink-0 h-[calc(var(--app-tabbar-height)+env(safe-area-inset-bottom))] w-full grid-cols-5 border-t border-line bg-white pb-[env(safe-area-inset-bottom)] lg:hidden">
      {TABS.map(({ to, label, icon: Icon }) => (
        <Link
          key={to}
          to={to}
          aria-current={active?.to === to ? 'page' : undefined}
          className={
            `flex flex-col items-center justify-center gap-[3px] text-[11px] ${
              active?.to === to ? 'font-bold text-woori-deep' : 'text-ink-mute'
            }`
          }
        >
          <Icon size={24} strokeWidth={1.8} />
          {label}
        </Link>
      ))}
    </nav>
  )
}

/** PC에서는 주요 메뉴를 왼쪽에 고정해 상세 화면에서도 이동할 수 있게 한다. */
export function DesktopNav() {
  const { pathname } = useLocation()
  const active = activeTabForPath(TABS, pathname)
  const { memberId, epoch: sessionEpoch, storeId } = useStoreScope()
  const assistantEnabled = useAiAssistantStore((state) => state.isAssistantEnabled)
  const reserveAssistantSpace = Boolean(memberId && storeId && assistantEnabled)
  return (
    <aside className={`contents lg:sticky lg:top-0 lg:flex lg:h-dvh lg:w-60 lg:shrink-0 lg:flex-col lg:border-r lg:border-line lg:bg-white lg:p-6 ${reserveAssistantSpace ? 'lg:pb-48' : ''}`}>
      <Link to="/" className="mb-10 hidden shrink-0 items-center gap-3 rounded-lg focus-visible:outline-2 focus-visible:outline-woori-blue lg:flex">
        <span className="flex size-11 shrink-0 items-center justify-center rounded-2xl bg-woori-deep text-white">
          <Coffee size={24} aria-hidden="true" />
        </span>
        <span>
          <span className="block text-h1 font-bold text-woori-deep">난소공</span>
          <span className="block text-caption text-ink-sub">AI 매장 운영 에이전트</span>
        </span>
      </Link>
      <nav aria-label="주요 메뉴" className="hidden min-h-0 flex-col gap-2 overflow-y-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden lg:flex lg:flex-1">
        {DESKTOP_TABS.map(({ to, label, icon: Icon }) => (
          <Link
            key={to}
            to={to}
            aria-current={active?.to === to ? 'page' : undefined}
            className={
              `flex items-center gap-3 rounded-input px-4 py-3.5 text-body font-bold transition-colors focus-visible:outline-2 focus-visible:outline-woori-blue ${
                active?.to === to ? 'bg-woori-tint text-woori-deep' : 'text-ink-sub hover:bg-surface-muted hover:text-ink'
              }`
            }
          >
            <Icon size={22} aria-hidden="true" />
            {label}
          </Link>
        ))}
      </nav>
      {memberId && storeId && <AiFeatureAssistant key={`${memberId}:${sessionEpoch}:${storeId}`} />}
      {memberId && storeId && <AiJobAlerts key={`alerts:${memberId}:${sessionEpoch}:${storeId}`} />}
    </aside>
  )
}

/**
 * 화면 틀 — Figma 프레임 1개 = Screen 1개
 * @param {string} title  헤더 제목
 * @param {boolean} back  뒤로가기 표시
 * @param {boolean} settings 설정 버튼 표시 (홈)
 * @param {boolean} tab   하단 탭바 표시
 * @param {boolean} wide  대시보드처럼 여러 열을 쓰는 화면
 * @param {boolean} compact 홈 요약 화면의 간격 축소
 * @param {boolean} fit   PC(lg)에서 화면 높이 · 폭에 꼭 맞춘다 (페이지 아래가 잘리지 않게, 넘치는 목록은 그 칸 안에서 스크롤). 홈 대시보드용
 * @param {React.ReactNode} headerActions 헤더 오른쪽에 표시할 도메인별 동작
 * @param {React.ReactNode} eyebrow 제목 위 작은 줄 (예: 홈의 매장 선택)
 * @param {string|number|(() => string|number)} backTo 뒤로가기를 위 화면 대신 이 주소로 (예: 등록을 마친 결과 화면 → 홈). -1 은 기록 되돌리기, 함수면 누를 때 정한다
 */
const screenScrollPositions = new Map()

export function Screen({ title, eyebrow, back = true, backTo, settings = false, tab = false, center = false, wide = false, compact = false, fit = false, headerActions, children }) {
  const { pathname, key } = useLocation()
  const { memberId, epoch: sessionEpoch, storeId } = useStoreScope()
  const mainRef = useRef(null)
  useLayoutEffect(() => {
    const main = mainRef.current
    main.scrollTop = screenScrollPositions.get(key) ?? 0
    const remember = () => screenScrollPositions.set(key, main.scrollTop)
    main.addEventListener('scroll', remember, { passive: true })
    return () => main.removeEventListener('scroll', remember)
  }, [key])
  const primaryTab = tab ? activeTabForPath(TABS, pathname) : undefined
  return (
    <div className="fixed inset-x-0 top-[var(--offline-banner-height)] bottom-0 flex h-[calc(100dvh-var(--offline-banner-height))] min-h-0 flex-col overflow-hidden bg-white">
      <Header
        title={title} showTitle={!primaryTab} eyebrow={eyebrow ?? (primaryTab ? <StoreSwitcher /> : undefined)} back={back} backTo={backTo} settings={settings || tab}
        actions={headerActions ?? (primaryTab ? <HeaderContext /> : tab ? <HeaderNotifications /> : undefined)}
      />
      <div className="relative flex min-h-0 flex-1 flex-col overflow-hidden">
        <ScreenPullToRefresh key={`${key}:${memberId}:${sessionEpoch}:${storeId}`} scrollRef={mainRef} enabled={Boolean(primaryTab && memberId && storeId)} />
        <main
          ref={mainRef}
          data-screen-scroll
          aria-label={title}
          className={`mx-auto flex min-h-0 w-full min-w-0 flex-1 flex-col gap-5 overflow-y-auto overscroll-y-none [&>*]:shrink-0 px-screen pt-3 sm:gap-5 md:px-6 lg:px-8 lg:pt-4 ${compact ? 'lg:pb-6' : 'lg:pb-10'} ${wide ? 'max-w-6xl' : 'max-w-3xl'} ${fit ? 'lg:min-h-0 lg:max-w-none' : ''} ${tab ? 'pb-4' : 'pb-7'} ${
            center ? 'items-center' : ''
          }`}
        >
          {children}
        </main>
      </div>
      {tab && <TabBar />}
    </div>
  )
}
