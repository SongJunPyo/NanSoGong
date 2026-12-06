import { useEffect } from 'react'
import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { jobView } from '@/features/purchase/suggestionModel'
import { useSuggestionJob } from '@/features/purchase/suggestionQueries'

/**
 * 24-2 AI 가 후보를 찾는 중 (#466) — [발주 신청]으로 시작한 작업을 2초마다 보고, 제안이 저장되면 그 제안(24-1)으로 바꾼다
 *   ?item=우유 : 화면에 보여 줄 품목 이름 (작업 응답에는 품목 이름이 없다)
 */
export default function SuggestionJobPage() {
  const { jobId } = useParams()
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const job = useSuggestionJob(jobId)
  const view = jobView(job.data)
  const item = params.get('item')

  useEffect(() => {
    if (view.state === 'done') navigate(`/orders/recommendation/${view.suggestionId}`, { replace: true })
  }, [view.state, view.suggestionId, navigate])

  return (
    <Screen title="발주 제안" backTo="/orders/recommendation">
      {job.isError ? (
        <EmptyState kind="error" description={job.error.message} action={<Button onClick={() => job.refetch()}>다시 시도</Button>} />
      ) : view.state === 'running' || view.state === 'done' ? (
        <section role="status" className="flex flex-col items-center gap-3 px-4 py-12 text-center">
          <span className="size-10 animate-spin rounded-full border-4 border-woori-tint border-t-woori-deep" aria-hidden="true" />
          <p className="text-h2 font-bold text-ink">{item ? `${item} 살 곳을 찾고 있어요` : '살 곳을 찾고 있어요'}</p>
          <p className="text-label text-ink-sub">지정 상품을 먼저 확인하고, 안 되면 다른 쇼핑몰에서 대안을 최대 2개 찾아요. 이 화면을 나가도 계속 찾아요.</p>
          <Button variant="outline" to="/orders/recommendation">
            발주 제안 목록으로
          </Button>
        </section>
      ) : view.state === 'empty' ? (
        <EmptyState
          kind="no-results"
          title="살 수 있는 후보를 찾지 못했어요"
          description="품절이거나 가격 · 도착일 기준을 넘었어요. 잠시 뒤 재고 화면에서 다시 발주 신청해 주세요."
          action={<Button to="/inventory">재고로 가기</Button>}
        />
      ) : (
        <EmptyState
          kind="error"
          title="후보를 찾다가 멈췄어요"
          description={view.errorCode === 'TIMED_OUT' ? '시간이 너무 오래 걸렸어요. 다시 발주 신청해 주세요.' : '잠시 뒤 재고 화면에서 다시 발주 신청해 주세요.'}
          action={<Button to="/inventory">재고로 가기</Button>}
        />
      )}
    </Screen>
  )
}
