import { useEffect } from 'react'
import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { jobFailText, jobView } from '@/features/purchase/suggestionModel'
import { useSuggestionJob } from '@/features/purchase/suggestionQueries'
import { useBackToList } from '@/features/purchase/useBackToList'
import { useStoreScope } from '@/hooks/useStoreScope'
import { aiJobScope, useAiJobNoticeStore, useAiSheetOpen } from '@/store/useAiJobNoticeStore'

/**
 * 24-2 AI 가 후보를 찾는 중 (#466) — [발주 추천 받기]로 시작한 작업을 2초마다 보고, 제안이 저장되면 그 제안(24-1)으로 바꾼다
 *   ?item=우유 : 화면에 보여 줄 품목 이름 (작업 응답에는 품목 이름이 없다)
 *   ?alt=9 : 주 거래처 추천 9의 대안 추천 받기 작업. 못 찾으면 그 추천이 그대로 있으니 그 추천으로 돌아간다
 *   ?base=9 : 추천 9의 다시 추천받기 작업. 못 찾으면 추천 9가 그대로 있으니 그 추천으로 돌아간다
 */
export default function SuggestionJobPage() {
  const { jobId } = useParams()
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const job = useSuggestionJob(jobId)
  const list = useBackToList()
  const view = jobView(job.data)
  const item = params.get('item')
  const alt = params.get('alt')
  const base = params.get('base')
  const fail = jobFailText(view.errorCode, { alternatives: Boolean(alt), regenerated: Boolean(base) })
  // 이 화면이 결과로 바로 넘어가므로, 보고 있는 동안 끝나면 AI 도우미가 따로 알리지 않는다
  useAiSheetOpen(`PURCHASE:${jobId}`, true)
  const { memberId, storeId } = useStoreScope()
  const finished = Boolean(job.data) && view.state !== 'running'

  // 이 화면이 끝난 것을 먼저 보면, 넘어가기 전에 기기에서 지운다 (AiJobAlerts 가 뒤늦게 보고 알리지 않게)
  useEffect(() => {
    if (finished) useAiJobNoticeStore.getState().forgetJob(aiJobScope(memberId, storeId), 'PURCHASE', jobId)
  }, [finished, memberId, storeId, jobId])

  useEffect(() => {
    if (view.state === 'done') navigate(`/orders/recommendation/${view.suggestionId}`, { replace: true, state: list.state })
  }, [view.state, view.suggestionId, navigate, list.state])

  return (
    <Screen title="발주 제안" backTo={list.backTo}>
      {job.isError ? (
        <EmptyState kind="error" description={job.error.message} action={<Button onClick={() => job.refetch()}>다시 시도</Button>} />
      ) : view.state === 'running' || view.state === 'done' ? (
        <section role="status" className="flex flex-col items-center gap-3 px-4 py-12 text-center">
          <span className="size-10 animate-spin rounded-full border-4 border-woori-tint border-t-woori-deep" aria-hidden="true" />
          <p className="text-h2 font-bold text-ink">
            {alt ? `${item ? `${item} ` : ''}대신 살 상품을 찾고 있어요` : item ? `${item} 살 곳을 찾고 있어요` : '살 곳을 찾고 있어요'}
          </p>
          <p className="text-label text-ink-sub">
            {alt
              ? '주 거래처 추천은 그대로 두고, 대신 살 다른 상품을 최대 2개 찾아요. 이 화면을 나가도 계속 찾아요.'
              : '지정 상품을 먼저 확인하고, 안 되면 다른 쇼핑몰에서 대안을 최대 2개 찾아요. 이 화면을 나가도 계속 찾아요.'}
          </p>
          {/* 이 화면을 목록으로 바꾼다: 남겨 두면 뒤로 가기 때 이 화면이 다시 열려 제안 상세로 넘어간다 */}
          <Button variant="outline" onClick={list.goList}>
            검토 대기 목록으로
          </Button>
        </section>
      ) : (
        <EmptyState
          kind="error"
          title={fail.title}
          description={fail.description}
          action={
            // 쇼핑몰 로그인이 풀렸으면 다시 연결을 먼저 권하고, 돌아갈 곳은 그 아래에 둔다
            <div className="flex flex-col gap-2">
              {fail.reconnect && <Button to="/settings/integrations/malls">쇼핑몰 다시 연결</Button>}
              {alt ? (
                <Button variant={fail.reconnect ? 'outline' : 'primary'} onClick={() => navigate(`/orders/recommendation/${alt}`, { replace: true, state: list.state })}>주 거래처 추천으로</Button>
              ) : base ? (
                <Button variant={fail.reconnect ? 'outline' : 'primary'} onClick={() => navigate(`/orders/recommendation/${base}`, { replace: true, state: list.state })}>원래 추천으로</Button>
              ) : (
                <Button variant={fail.reconnect ? 'outline' : 'primary'} to="/inventory">재고로 가기</Button>
              )}
            </div>
          }
        />
      )}
    </Screen>
  )
}
