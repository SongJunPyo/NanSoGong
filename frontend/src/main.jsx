import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ReactQueryDevtools } from '@tanstack/react-query-devtools'
import '@kfonts/nexon-lv1-gothic'   // 넥슨Lv1고딕 (Light 300 · Regular 400 · Bold 700)
import './index.css'
import AppRouter from './AppRouter.jsx'   // 화면 라우터 (기존 환경 확인판 App 은 /dev 로 이동)

// 🔄 TanStack Query: 서버 데이터를 가져오고 · 캐시하고 · 다시 가져오는 일을 맡긴다
const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 30_000,    // 30초 동안은 같은 데이터를 다시 요청하지 않는다
      retry: 1,
    },
  },
})

// 🖥️ 다른 화면 안(iframe)에 열리면 <html data-embedded> 를 단다 → mobile-layout.css 가 앱 폭을 그 화면 전체로 넓힌다.
// 토스 POS 의 난소공 탭(pos-tab/)이 이 경우다. 다른 사이트의 top 은 속성을 읽지 않고 비교만 한다
try {
  if (window.self !== window.top) document.documentElement.setAttribute('data-embedded', '')
} catch {
  document.documentElement.setAttribute('data-embedded', '')   // 비교조차 막히면 iframe 안이다
}

const SHOW_DEVTOOLS = new URLSearchParams(window.location.search).has('devtools')

createRoot(document.getElementById('root')).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <AppRouter />
      {/* 개발 중에만 보이는 쿼리 상태 창 (배포 빌드에서는 자동 제외)
          오른쪽 아래 버튼이 하단 탭 · 주요 버튼을 가려서, 주소에 ?devtools 를 붙여 열었을 때만 띄운다 */}
      {SHOW_DEVTOOLS && <ReactQueryDevtools initialIsOpen={false} />}
    </QueryClientProvider>
  </StrictMode>,
)

// 📡 iframe 안이면 바깥 화면에 "웹앱이 떴다" 고 알린다. POS 탭(pos-tab/)은 이 신호를 받아야 안내 화면을 숨긴다
// (iframe 은 불러오기에 실패해 브라우저 오류 화면이 떠도 load 를 내므로 load 만으로는 알 수 없다). 비밀 값이 없어 대상 출처는 가리지 않는다
if (document.documentElement.hasAttribute('data-embedded')) {
  window.parent.postMessage({ type: 'nsg-ready' }, '*')
}
