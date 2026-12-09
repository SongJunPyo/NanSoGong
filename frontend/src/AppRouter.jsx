import { BrowserRouter, Link, Navigate, Route, Routes, useLocation, useNavigationType } from 'react-router-dom'
import { Suspense, useEffect, useRef } from 'react'
import { rememberScreen } from '@/utils/navigation'
import App from '@/App'
import { DesktopNav } from '@/components/common/layout'
import { ROUTES } from '@/routes'
import AuthGuard from '@/components/auth/AuthGuard'
import LockGuard from '@/components/auth/LockGuard'
import { useAuthStore } from '@/store/useAuthStore'
import { Toaster } from '@/components/ui/toast'
import { OfflineBanner } from '@/components/common/OfflineBanner'
import UiShowcasePage from '@/components/common/UiShowcasePage'
import ScreenErrorBoundary from '@/components/common/ScreenErrorBoundary'

// 예시 id — 화면 목록에서 바로 열어 볼 때 쓴다
const sampleId = (path) =>
  path.startsWith('/promotions')
    ? 'latte-set'
    : path.startsWith('/orders')
      ? 'o1'
      : path.startsWith('/corrections')
        ? 'c1'
        : path.startsWith('/reapproval')
          ? 'o2'
          : path.startsWith('/menu')
            ? 'latte'
            : 'milk'

/** /screens — Figma 프레임별 화면 바로가기 (개발용) */
function ScreenIndex() {
  return (
    <div className="mx-auto grid max-w-6xl gap-1 p-5 md:grid-cols-2 lg:p-8 xl:grid-cols-3">
      <h1 className="mb-2 text-h1 font-bold text-ink md:col-span-2 xl:col-span-3">화면 목록 ({ROUTES.length})</h1>
      <Link to="/dev" className="mb-2 text-label text-woori-blue">
        개발 환경 연결 확인 (/dev) ›
      </Link>
      {ROUTES.map(([figma, path, , uf]) => (
        <Link
          key={path}
          to={path.replace(':id', sampleId(path))}
          className="flex items-center gap-2 border-b border-line py-2.5 text-label"
        >
          <span className="font-medium text-ink">{figma}</span>
          <span className="ml-auto text-caption text-ink-mute">{uf}</span>
        </Link>
      ))}
    </div>
  )
}

/** 앱 화면 라우터 — main.jsx 에서 렌더 (기존 환경 확인판 App 은 /dev 로 이동) */
export default function AppRouter() {
  return (
    <BrowserRouter>
      <div className="min-h-dvh bg-[#f2f3f5]">
        <ScrollToTop />
        <RememberScreens />
        <AppLayout />
      </div>
      <Toaster />
      <OfflineBanner />
    </BrowserRouter>
  )
}

/** 새 화면으로 가면 맨 위부터 (탭을 옮겼는데 이전 화면의 스크롤 위치가 남지 않게). 뒤로 가기는 브라우저가 위치를 되살린다 */
function ScrollToTop() {
  const { pathname } = useLocation()
  const type = useNavigationType()
  useEffect(() => {
    if (type !== 'POP') window.scrollTo(0, 0)
  }, [pathname, type])
  return null
}

const ROUTE_PATHS = ROUTES.map(([, path]) => path)

/** 헤더 ← 가 위 화면으로 갈지 기록을 되돌릴지 정하도록, 화면을 옮길 때마다 앞 화면을 기억한다 */
function RememberScreens() {
  const location = useLocation()
  const type = useNavigationType()
  const last = useRef(location)
  useEffect(() => {
    rememberScreen(type, last.current, location, ROUTE_PATHS)
    last.current = location
  }, [location, type])
  return null
}

function AppLayout() {
  const { pathname } = useLocation()
  const token = useAuthStore((state) => state.accessToken)
  // 가입·초기 설정·잠금 화면은 하단 메뉴와 도우미를 표시하지 않는다.
  const accountScreen = ['/login', '/signup', '/find-password', '/onboarding', '/lock'].some(
    (path) => pathname === path || pathname.startsWith(`${path}/`),
  )

  return (
    <div className="mobile-app-frame">
      {!accountScreen && <DesktopNav />}
      <div className="relative min-h-dvh min-w-0 flex-1 bg-white">
        <ScreenErrorBoundary pathname={pathname}>
        <Suspense fallback={<main role="status" className="p-8 text-label text-ink-sub">화면을 불러오는 중이에요.</main>}>
          <Routes>
          {ROUTES.map(([figma, path, Page]) => (
            <Route key={figma} path={path} element={['/login', '/signup', '/signup/business', '/signup/complete', '/find-password'].includes(path) ? <Page /> : <AuthGuard><LockGuard><Page /></LockGuard></AuthGuard>} />
          ))}
          <Route path="/dev" element={<AuthGuard><App /></AuthGuard>} />
          <Route path="/dev/ui" element={<AuthGuard><UiShowcasePage /></AuthGuard>} />
          <Route path="/screens" element={<AuthGuard><ScreenIndex /></AuthGuard>} />
          <Route path="*" element={<Navigate to={token ? '/' : '/login'} replace />} />
          </Routes>
        </Suspense>
        </ScreenErrorBoundary>
      </div>
    </div>
  )
}
