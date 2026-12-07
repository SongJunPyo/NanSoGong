import { useEffect } from 'react'
import { useNavigate } from 'react-router-dom'
import { useQueries } from '@tanstack/react-query'
import { request } from '@/api/client'
import { createAgentApi } from '@/api/agent-server'
import { toast } from '@/components/ui/toast'
import { useStoreScope } from '@/hooks/useStoreScope'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { AI_JOB_KINDS, aiJobNotice, aiJobScope, useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'
import { AGENT_JOB_FINISHED, pollAgentJob } from '@/utils/agentJob'

const agentApi = createAgentApi(request)
const NO_JOBS = []

/**
 * 화면을 떠나도 AI 작업이 끝나면 알려 준다 (로그인 · 매장 선택 뒤 모든 화면에 하나).
 * 신메뉴 추천 · 쿠폰 추천 · 매출 진단이 기기에 남긴 작업 번호를 2초마다 확인해, 끝나면 AI 도우미로 알린다.
 * 앱을 껐다 다시 열면 그때 이어서 확인한다. 그 작업의 추천 팝업이 열려 있으면 팝업이 결과를 보여 주므로 알리지 않는다.
 */
export default function AiJobAlerts() {
  const navigate = useNavigate()
  const { memberId, epoch, storeId } = useStoreScope()
  const scope = aiJobScope(memberId, storeId)
  const jobs = useAiJobNoticeStore((state) => state.jobs[scope] ?? NO_JOBS)
  const results = useQueries({ queries: jobs.map((entry) => ({
    queryKey: ['ai-job-alert', memberId, epoch, storeId, entry.jobId],
    queryFn: ({ signal }) => agentApi.getJob(storeId, entry.jobId, { signal }),
    enabled: Boolean(scope),
    retry: false,
    refetchOnWindowFocus: false,
    refetchInterval: pollAgentJob(),
  })) })

  // 끝난 작업마다 한 번 알리고 기기에서 지운다. 작업이 없거나(404) 권한이 없으면(403) 알리지 않고 지운다.
  // 네트워크 오류면 남겨 두고 다음에 앱을 열 때 다시 확인한다
  const settled = jobs.map((entry, index) => {
    const result = results[index]
    if ([403, 404].includes(result?.error?.status)) return { entry, job: null }
    return AGENT_JOB_FINISHED.includes(result?.data?.status) ? { entry, job: result.data } : null
  }).filter(Boolean)
  const settledKey = settled.map(({ entry }) => entry.jobId).join(',')
  useEffect(() => {
    if (!settled.length) return
    const store = useAiJobNoticeStore.getState()
    for (const { entry, job } of settled) {
      store.forgetJob(scope, entry.jobId)
      if (job && !store.openSheets[AI_JOB_KINDS[entry.kind]?.sheet]) store.showNotice(aiJobNotice(entry.kind, job))
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 끝난 작업 목록이 바뀔 때만
  }, [settledKey, scope])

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
