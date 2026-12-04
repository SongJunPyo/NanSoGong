import { Link, useLocation, useNavigate } from 'react-router-dom'
import { Ticket, ChevronLeft, Coffee, Home, Package, Settings, Wallet } from 'lucide-react'
import { HeaderNotifications } from '@/components/home/HomeNotifications'
import HeaderContext from '@/components/common/HeaderContext'
import StoreSwitcher from '@/components/common/StoreSwitcher'
import { activeTabForPath } from '@/utils/navigation'
import AiFeatureAssistant from '@/components/assistant/AiFeatureAssistant'
import { useAuthStore } from '@/store/useAuthStore'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { useStoreSelection } from '@/store/useStoreSelection'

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

/** 상단 헤더 — Figma 'HF/Header' (뒤로가기 · 제목 · 설정 버튼). 바탕은 연한 파랑(woori-tint) */
export function Header({ title, subtitle, eyebrow, back = true, backTo, settings = false, actions }) {
  const navigate = useNavigate()
  const storeHeader = Boolean(subtitle && eyebrow)
  const backButton = back && (
    <button type="button" aria-label="뒤로" onClick={() => (backTo ? navigate(backTo, { replace: true }) : navigate(-1))} className="-ml-1 p-1 text-ink">
      <ChevronLeft size={24} strokeWidth={2.2} />
    </button>
  )
  const heading = subtitle ? (
    <span className="flex min-w-0 items-center gap-2 sm:gap-3">
      <span className="min-w-0 break-words">{title}</span>
      <span className="min-w-0 truncate border-l border-ink-mute/40 pl-2 text-caption font-normal text-ink-sub sm:pl-3 sm:text-label">{subtitle}</span>
    </span>
  ) : title
  return (
    <header
      className={`sticky top-0 z-30 min-w-0 items-center gap-1 bg-woori-tint px-4 sm:gap-2 sm:px-5 lg:border-b lg:border-woori-blue/10 lg:px-8 ${
        storeHeader ? 'grid min-h-[76px] grid-cols-[minmax(0,1fr)_auto] py-2 min-[480px]:flex sm:min-h-20' : eyebrow ? 'flex min-h-[60px] py-2 lg:min-h-20' : 'flex h-[60px] lg:h-20'
      }`}
    >
      {!storeHeader && backButton}
      <div className={storeHeader ? 'contents min-[480px]:flex min-[480px]:min-w-0 min-[480px]:flex-1 min-[480px]:flex-col' : 'flex min-w-0 flex-col'}>
        {eyebrow && <div className="col-start-1 row-start-1 flex min-w-0 items-center gap-1">{storeHeader && backButton}<div className="min-w-0">{eyebrow}</div></div>}
        <h1 className={`${storeHeader ? 'col-span-2 col-start-1 row-start-2 min-w-0 whitespace-normal break-words' : 'truncate'} text-[min(20px,5.1vw)] font-bold text-ink sm:text-[22px]`}>{heading}</h1>
      </div>
      {(actions || settings) && (
        <div className="relative col-start-2 row-start-1 ml-auto flex shrink-0 items-center gap-0 sm:gap-2">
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
  { to: '/inventory', label: '재고', subtitle: '우리 매장 재고 관리', icon: Package, also: ['/orders', '/receiving'] },
  { to: '/menu', label: '메뉴', subtitle: '우리 매장 메뉴 관리', icon: Coffee },
  { to: '/', label: '홈', subtitle: '오늘의 매장 운영', icon: Home, also: ['/home/calm'] },
  { to: '/finance', label: '금융', subtitle: '우리 매장 자금 관리', icon: Wallet, also: ['/sales'] },
  { to: '/benefits', label: '혜택', subtitle: '우리 매장 혜택 관리', icon: Ticket, also: ['/promotions', '/sales/promotions'] },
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
    <nav aria-label="모바일 주요 메뉴" className="fixed inset-x-0 bottom-0 z-20 grid h-[calc(84px+env(safe-area-inset-bottom))] w-full grid-cols-5 border-t border-line bg-white pb-[calc(24px+env(safe-area-inset-bottom))] lg:hidden">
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
  const memberId = useAuthStore((state) => state.user?.memberId)
  const sessionEpoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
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
 * @param {string} backTo 뒤로가기를 이전 화면 대신 이 주소로 (예: 등록을 마친 결과 화면 → 홈)
 */
export function Screen({ title, eyebrow, back = true, backTo, settings = false, tab = false, center = false, wide = false, compact = false, fit = false, headerActions, children }) {
  const { pathname } = useLocation()
  const primaryTab = tab ? activeTabForPath(TABS, pathname) : undefined
  return (
    <div className={`flex min-h-dvh flex-col bg-white ${fit ? 'lg:h-dvh' : ''}`}>
      <Header
        title={title} subtitle={primaryTab?.subtitle} eyebrow={eyebrow ?? (primaryTab ? <StoreSwitcher /> : undefined)} back={back} backTo={backTo} settings={settings || tab}
        actions={headerActions ?? (primaryTab ? <HeaderContext /> : tab ? <HeaderNotifications /> : undefined)}
      />
      <main
        className={`mx-auto flex w-full min-w-0 flex-1 flex-col gap-4 px-screen pt-2 md:px-6 lg:px-8 ${compact ? 'lg:gap-4 lg:pt-4 lg:pb-6' : 'lg:gap-6 lg:pt-6 lg:pb-10'} ${wide ? 'max-w-6xl' : 'max-w-3xl'} ${fit ? 'lg:min-h-0 lg:max-w-none' : ''} ${tab ? 'pb-[calc(112px+env(safe-area-inset-bottom))]' : 'pb-7'} ${
          center ? 'items-center' : ''
        }`}
      >
        {children}
      </main>
      {tab && <TabBar />}
    </div>
  )
}
