import { useCallback, useEffect } from 'react'
import { useNavigate } from 'react-router-dom'
import { toast } from '@/components/ui/toast'
import { useNewMenuSuggestAlert } from '@/features/menu/queries'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'

const menuNotice = (job) => job.status === 'SUCCEEDED'
  ? { id: `job:${job.jobId}`, title: 'AI 신메뉴 추천이 도착했어요', body: '추천 메뉴와 레시피 초안을 확인해 보세요.',
    link: job.suggestionId ? `/menu/recommendations?suggestionId=${job.suggestionId}` : '/menu/recommendations#ai-menu-recommendations' }
  : { id: `job:${job.jobId}`, title: 'AI 신메뉴 추천을 만들지 못했어요', body: '메뉴 화면에서 다시 추천받아 주세요.', link: '/menu/recommendations#ai-menu-recommendations' }

/**
 * 화면을 떠나도 AI 작업이 끝나면 알려 준다 (로그인 · 매장 선택 뒤 모든 화면에 하나).
 * 신메뉴 추천: 기기에 남긴 작업 번호를 계속 확인해 끝나면 AI 도우미로 알린다. 앱을 껐다 다시 열면 그때 이어서 확인한다.
 * 추천 팝업이 열려 있으면 팝업이 결과를 보여 주므로 알리지 않는다.
 */
export default function AiJobAlerts() {
  const navigate = useNavigate()
  const showNotice = useAiJobNoticeStore((state) => state.showNotice)
  const onMenuFinished = useCallback((job) => {
    if (!useAiJobNoticeStore.getState().menuSheetOpen) showNotice(menuNotice(job))
  }, [showNotice])
  useNewMenuSuggestAlert(onMenuFinished)

  // AI 도우미를 꺼 둔 사장님에게는 토스트로 알린다
  const assistantEnabled = useAiAssistantStore((state) => state.isAssistantEnabled)
  const notice = useAiJobNoticeStore((state) => state.notice)
  useEffect(() => {
    if (!notice || assistantEnabled) return
    useAiJobNoticeStore.getState().clearNotice()
    toast(notice.title, { tone: 'info', undo: () => navigate(notice.link), undoLabel: '보러 가기' })
  }, [notice, assistantEnabled, navigate])

  return null
}
