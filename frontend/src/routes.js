// 화면 경로 목록 — [Figma 프레임 이름, 경로, 화면 컴포넌트, 유저 플로우]
// 새 화면을 만들면 여기 한 줄 추가한다
import { lazy } from 'react'
import LoginPage from '@/features/auth/pages/LoginPage'
import SignupPage from '@/features/auth/pages/SignupPage'
import FindPasswordPage from '@/features/auth/pages/FindPasswordPage'
import SignupCompletePage from '@/components/auth/SignupCompletePage'
import ConnectPage from '@/features/integration/pages/ConnectPage'
import ConnectAuthPage from '@/features/integration/pages/ConnectAuthPage'
import InitialStockPage from '@/features/integration/pages/InitialStockPage'
import RecipeConnectPage from '@/features/integration/pages/RecipeConnectPage'
import HomePage from '@/features/home/pages/HomePage'
import HomeCalmPage from '@/features/home/pages/HomeCalmPage'
import WeatherPage from '@/features/weather/pages/WeatherPage'
import SuggestionsPage from '@/features/home/pages/SuggestionsPage'
import CouponCreatePage from '@/features/coupon/pages/CouponCreatePage'
import PromotionHubPage from '@/features/coupon/pages/PromotionHubPage'
import PromotionDetailPage from '@/features/coupon/pages/PromotionDetailPage'
import PromotionEditPage from '@/features/coupon/pages/PromotionEditPage'
import PromotionApprovePage from '@/features/coupon/pages/PromotionApprovePage'
import PromotionResultPage from '@/features/coupon/pages/PromotionResultPage'
import ResultsPage from '@/features/agent/pages/ResultsPage'
import ReapprovalPage from '@/features/agent/pages/ReapprovalPage'
import RejectPage from '@/features/agent/pages/RejectPage'
import OnHoldPage from '@/features/agent/pages/OnHoldPage'
import InventoryPage from '@/features/inventory/pages/InventoryPage'
import ItemEditPage from '@/features/inventory/pages/ItemEditPage'
import ItemDetailPage from '@/features/inventory/pages/ItemDetailPage'
import ItemInitialStockPage from '@/features/inventory/pages/ItemInitialStockPage'
import WeeklyCheckPushPage from '@/features/inventory/pages/WeeklyCheckPushPage'
import AdjustPage from '@/features/inventory/pages/AdjustPage'
import DiscardPage from '@/features/inventory/pages/DiscardPage'
import OrderRecommendationPage from '@/features/purchase/pages/OrderRecommendationPage'
import SuggestionDetailPage from '@/features/purchase/pages/SuggestionDetailPage'
import SuggestionJobPage from '@/features/purchase/pages/SuggestionJobPage'
import SuggestionBatchPage from '@/features/purchase/pages/SuggestionBatchPage'
import SuggestionBatchItemPage from '@/features/purchase/pages/SuggestionBatchItemPage'
import OrderQueuePage from '@/features/purchase/pages/OrderQueuePage'
import CheckoutPage from '@/features/purchase/pages/CheckoutPage'
import CheckoutReturnPage from '@/features/purchase/pages/CheckoutReturnPage'
import OrderListPage from '@/features/purchase/pages/OrderListPage'
import OrderStatusPage from '@/features/purchase/pages/OrderStatusPage'
import DirectOrderPage from '@/features/purchase/pages/DirectOrderPage'
import ReceivingPage from '@/features/purchase/pages/ReceivingPage'
import CorrectionNewPage from '@/features/purchase/pages/CorrectionNewPage'
import CorrectionProgressPage from '@/features/purchase/pages/CorrectionProgressPage'
import MenuPage from '@/features/menu/pages/MenuPage'
import MenuEditPage from '@/features/menu/pages/MenuEditPage'
import MenuAnalysisPage from '@/features/menu/pages/MenuAnalysisPage'
import MenuRecommendPage from '@/features/menu/pages/MenuRecommendPage'
import MenuAddedPage from '@/features/menu/pages/MenuAddedPage'
import SalesPage from '@/features/sales/pages/SalesPage'
import WeeklySalesAnalysisPage from '@/features/sales/pages/WeeklySalesAnalysisPage'
import CashflowPage from '@/features/sales/pages/CashflowPage'
import CashflowDisconnectedPage from '@/features/sales/pages/CashflowDisconnectedPage'
import SalesCalendarPage from '@/features/sales/pages/SalesCalendarPage'
import SalesMenuPage from '@/features/sales/pages/SalesMenuPage'
import CostsPage from '@/features/sales/pages/CostsPage'
import CostNewPage from '@/features/sales/pages/CostNewPage'
import CostEditPage from '@/features/sales/pages/CostEditPage'
import CostManagePage from '@/features/sales/pages/CostManagePage'
import CostClassifyPage from '@/features/sales/pages/CostClassifyPage'
import CostPayrollPage from '@/features/sales/pages/CostPayrollPage'
import PromotionPerformancePage from '@/features/coupon/pages/PromotionPerformancePage'
import SettingsPage from '@/features/store/pages/SettingsPage'
import StoreInfoPage from '@/features/store/pages/StoreInfoPage'
import MemberInfoPage from '@/features/auth/pages/MemberInfoPage'
import IntegrationsPage from '@/features/integration/pages/IntegrationsPage'
import PosMenuMappingPage from '@/features/integration/pages/PosMenuMappingPage'
import MallConnectCallbackPage from '@/features/integration/pages/MallConnectCallbackPage'
import MallIntegrationsPage from '@/features/integration/pages/MallIntegrationsPage'
import PromotionSettingsPage from '@/features/coupon/pages/PromotionSettingsPage'
import NotificationSettingsPage from '@/features/store/pages/NotificationSettingsPage'
import LockSettingsPage from '@/features/store/pages/LockSettingsPage'
import LockScreenPage from '@/features/store/pages/LockScreenPage'

const SignupBusinessPage = lazy(() => import('@/features/auth/pages/SignupBusinessPage'))
const StoreSetupPage = lazy(() => import('@/components/store/StoreSetupPage'))
const FinancePage = lazy(() => import('@/features/finance/pages/FinancePage'))

export const ROUTES = [
  ['01 로그인', '/login', LoginPage, 'UF-01'],
  ['02 회원가입', '/signup', SignupPage, 'UF-01'],
  ['02-1 사업자등록번호 등록', '/signup/business', SignupBusinessPage, 'UF-01'],
  ['02-2 회원가입 완료', '/signup/complete', SignupCompletePage, 'UF-01'],
  ['03 비밀번호 찾기', '/find-password', FindPasswordPage, 'UF-01'],
  ['03-1 첫 매장 기본정보 설정', '/onboarding/store', StoreSetupPage, 'UF-02'],
  ['04 서비스 연동', '/onboarding/connect', ConnectPage, 'UF-03'],
  ['04-1 연동 인증', '/onboarding/connect/auth', ConnectAuthPage, 'UF-03'],
  ['05 초기 재고 입력', '/onboarding/stock', InitialStockPage, 'UF-04'],
  ['06 레시피·POS 메뉴 연결', '/onboarding/recipe', RecipeConnectPage, 'UF-04'],
  ['11 홈', '/', HomePage, 'UF-05'],
  ['11-2 홈 (긴급한 일 없음)', '/home/calm', HomeCalmPage, 'UF-05'],
  ['12 날씨·수요 예측', '/weather', WeatherPage, 'UF-05'],
  ['13 AI 운영 제안', '/suggestions', SuggestionsPage, 'UF-06'],
  ['14-0 쿠폰 (AI 추천 먼저)', '/promotions', PromotionHubPage, 'UF-07'],
  ['14 쿠폰 추천', '/promotions/:id', PromotionDetailPage, 'UF-07'],
  ['15 쿠폰 조건 수정', '/promotions/:id/edit', PromotionEditPage, 'UF-07'],
  ['16 쿠폰 발행 결정', '/promotions/:id/approve', PromotionApprovePage, 'UF-07'],
  ['16-1 POS 반영 결과 (성공 · 실패 · 확인 중)', '/promotions/coupons/:id', PromotionResultPage, 'UF-07'],
  ['17 실행 결과', '/results', ResultsPage, 'UF-20'],
  ['18 재승인 요청', '/reapproval/:id', ReapprovalPage, 'UF-19'],
  ['18-1 반려 사유', '/reject', RejectPage, 'UF-19'],
  ['18-2 보류한 일', '/on-hold', OnHoldPage, 'UF-19'],
  ['21 재고', '/inventory', InventoryPage, 'UF-10'],
  ['21-1 품목 등록·수정', '/inventory/items/:id/edit', ItemEditPage, 'UF-09'],
  ['22 품목 상세', '/inventory/items/:id', ItemDetailPage, 'UF-10'],
  ['22-1 초기 재고 입력', '/inventory/items/:id/initial-stock', ItemInitialStockPage, 'UF-09'],
  ['23-0 주간 재고 정비 알림', '/notifications/weekly-check', WeeklyCheckPushPage, 'UF-11'],
  ['23 실사 등록', '/inventory/adjust', AdjustPage, 'UF-11'],
  ['23-1 폐기·손실 등록', '/inventory/adjust/discard', DiscardPage, 'UF-11'],
  ['24 발주 제안 (발주 현황 [검토 대기]로 넘김)', '/orders/recommendation', OrderRecommendationPage, 'UF-12'],
  ['24-1 발주 제안 상세 (후보 고르기 · 수량 고치기 · 승인)', '/orders/recommendation/:suggestionId', SuggestionDetailPage, 'UF-12'],
  ['24-2 발주 제안 찾는 중', '/orders/recommendation/jobs/:jobId', SuggestionJobPage, 'UF-12'],
  ['24-6 한 번에 주문하기 (AI 발주 추천 묶음 승인)', '/orders/recommendation/batch', SuggestionBatchPage, 'UF-12'],
  ['24-7 발주 수정 (한 번에 주문하기의 [발주 수정], 승인 없음)', '/orders/recommendation/batch/:suggestionId', SuggestionBatchItemPage, 'UF-12'],
  ['24-3 쇼핑몰별 주문 대기', '/orders/queue', OrderQueuePage, 'UF-13'],
  ['24-4 결제만 남았어요', '/orders/checkout', CheckoutPage, 'UF-13'],
  ['24-5 결제 돌아오기', '/orders/checkout/return', CheckoutReturnPage, 'UF-13'],
  ['26-0 발주 현황', '/orders', OrderListPage, 'UF-13'],
  ['26 발주 상태', '/orders/:id', OrderStatusPage, 'UF-13'],
  ['26-1 직접 주문 등록', '/orders/:id/direct', DirectOrderPage, 'UF-13'],
  ['27 입고 확인', '/receiving', ReceivingPage, 'UF-14'],
  ['28 정정 요청', '/corrections/new', CorrectionNewPage, 'UF-14'],
  ['28-1 정정 요청 진행', '/corrections/:id', CorrectionProgressPage, 'UF-14'],
  ['31 메뉴', '/menu', MenuPage, 'UF-15'],
  ['32 메뉴·레시피 편집', '/menu/:id/edit', MenuEditPage, 'UF-15'],
  ['33 메뉴 분석', '/menu/analysis', MenuAnalysisPage, 'UF-16'],
  ['34 AI 메뉴 추천', '/menu/recommendations', MenuRecommendPage, 'UF-16'],
  ['35 메뉴 추가 완료', '/menu/recommendations/added', MenuAddedPage, 'UF-16'],
  ['41 매출', '/sales', SalesPage, 'UF-17'],
  ['41-4 주간 매출 분석', '/sales/weekly-analysis', WeeklySalesAnalysisPage, 'UF-17'],
  ['41-1 입출금', '/sales/cashflow', CashflowPage, 'UF-17'],
  ['41-2 입출금 (연동 실패)', '/sales/cashflow/disconnected', CashflowDisconnectedPage, 'UF-17'],
  ['41-3 메뉴별 판매', '/sales/menus', SalesMenuPage, 'UF-16'],
  ['42 매출 캘린더', '/sales/calendar', SalesCalendarPage, 'UF-17'],
  ['43 매출 분석', '/sales/costs', CostsPage, 'UF-18'],
  ['43-1 비용 추가', '/sales/costs/new', CostNewPage, 'UF-18'],
  ['43-2 거래 분류 확인', '/sales/costs/classify', CostClassifyPage, 'UF-18'],
  ['43-3 비용 관리', '/sales/costs/manage', CostManagePage, 'UF-18'],
  ['43-4 비용 수정', '/sales/costs/:expenseId/edit', CostEditPage, 'UF-18'],
  ['43-5 급여 합계 나누기', '/sales/costs/:expenseId/payroll', CostPayrollPage, 'UF-18'],
  ['44 쿠폰 관리', '/sales/promotions', PromotionPerformancePage, 'UF-08'],
  ['45 금융 · 매출', '/finance', SalesPage, 'UF-17'],
  ['45-1 금융 · 자금', '/finance/funds', FinancePage, '목업'],
  ['45-2 자금 흐름 캘린더', '/finance/funds/calendar', FinancePage, '목업'],
  ['46 쿠폰 생성', '/benefits', PromotionHubPage, 'UF-07'],
  ['46-2 쿠폰 직접 등록', '/benefits/create', CouponCreatePage, '화면 시연'],
  ['46-1 쿠폰 관리', '/benefits/performance', PromotionPerformancePage, 'UF-08'],
  ['51 설정', '/settings', SettingsPage, 'UF-02'],
  ['52 매장 정보', '/settings/store', StoreInfoPage, 'UF-02'],
  ['52-1 회원 정보', '/settings/member', MemberInfoPage, 'UF-02'],
  ['53 POS 서비스 연동', '/settings/integrations', IntegrationsPage, 'UF-03'],
  ['53-1 POS 메뉴 연결', '/settings/integrations/pos-menus', PosMenuMappingPage, 'UF-04'],
  ['53-2 외부 쇼핑몰 연동', '/settings/integrations/malls', MallIntegrationsPage, 'UF-13'],
  ['53-3 쇼핑몰 연결 콜백', '/settings/integrations/malls/:mallKey/callback', MallConnectCallbackPage, 'UF-13'],
  ['54 쿠폰 운영 설정', '/settings/promotion', PromotionSettingsPage, 'UF-07'],
  ['55 알림 설정', '/settings/notifications', NotificationSettingsPage, 'UF-11'],
  ['56 민감 정보 잠금', '/settings/lock', LockSettingsPage, 'UF-02'],
  ['57 잠금 화면', '/lock', LockScreenPage, 'UF-02'],
]
