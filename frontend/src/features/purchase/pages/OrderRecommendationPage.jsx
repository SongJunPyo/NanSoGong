import { Screen } from '@/components/common/layout'
import { Button, Card, H2, P, Pill } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { won } from '@/lib/format'
import { queueSummary } from '@/features/purchase/suggestionModel'
import { useOpenPurchaseSuggestions, useOrderQueues } from '@/features/purchase/suggestionQueries'
import { FROM_LIST } from '@/features/purchase/useBackToList'

/**
 * 24 발주 제안 (UF-12, #466) — 결정 전(검토 대기 · 보류) 발주 제안 목록. 품목 하나 = 제안 하나
 *   새 제안은 품목 상세의 [발주 추천 받기]로 시작한다 (#584). 승인한 쇼핑몰 품목은 주문 대기(24-3)에 모인다
 *   상세 · 주문 대기로 갈 때 FROM_LIST 를 넘겨, 그 화면의 뒤로 가기가 목록을 한 번 더 쌓지 않게 한다 (useBackToList)
 *   홈 · AI 도우미 · 매출 분석의 '발주 추천' 링크가 이 화면으로 온다
 *   주문 대기 요약: 만든 지 24시간이 지나도 결과를 입력하지 않은 단골 가게 수를 '결과 미입력'으로 (#423)
 */
export default function OrderRecommendationPage() {
  const suggestions = useOpenPurchaseSuggestions()
  const queues = useOrderQueues()
  const summary = queueSummary(queues.data)

  return (
    <Screen title="발주 제안">
      {summary.malls > 0 && (
        <Card tone="line" to="/orders/queue" state={FROM_LIST}>
          <div className="flex items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-1.5">
              <H2>주문 대기 {summary.malls}곳</H2>
              {summary.overdue > 0 && <Pill tone="warn">단골 가게 {summary.overdue}곳 결과 미입력</Pill>}
            </div>
            <span className="text-label font-bold text-woori-deep">보기 ›</span>
          </div>
          <P>
            승인한 {summary.lines}개 품목 · 최대 {won(summary.total)}원{summary.unpriced > 0 ? ' · 일부 단가 미정' : ''}. 쇼핑몰은 [주문서 만들기]를,
            단골 가게는 연락한 뒤 [주문 결과 입력]을 해야 주문이 나가요.
          </P>
        </Card>
      )}

      {suggestions.isPending ? (
        <p role="status" className="py-10 text-center text-label text-ink-sub">발주 제안을 불러오고 있어요</p>
      ) : suggestions.isError ? (
        <EmptyState kind="error" description={suggestions.error.message} action={<Button onClick={() => suggestions.refetch()}>다시 시도</Button>} />
      ) : suggestions.data.length === 0 ? (
        <EmptyState
          kind="done"
          title="검토할 발주 제안이 없어요"
          description="재고 화면에서 부족한 품목을 눌러 [발주 추천 받기]를 하면 AI가 살 곳과 수량을 찾아 드려요."
          action={<Button to="/inventory?status=SHORTAGE">부족 재고 보기</Button>}
        />
      ) : (
        <ul className="flex flex-col gap-3" aria-label="검토할 발주 제안">
          {suggestions.data.map((suggestion) => (
            <li key={suggestion.suggestionId}>
              <SuggestionRow suggestion={suggestion} />
            </li>
          ))}
        </ul>
      )}
    </Screen>
  )
}

function SuggestionRow({ suggestion }) {
  const candidates = suggestion.payload?.candidates ?? []
  const best = candidates[0]
  return (
    <Card to={`/orders/recommendation/${suggestion.suggestionId}`} state={FROM_LIST}>
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="text-body font-bold text-ink">{suggestion.title}</span>
        {suggestion.status === 'ON_HOLD' ? <Pill tone="amber">보류 중</Pill> : <Pill tone="blue">검토 대기</Pill>}
      </div>
      {suggestion.summary && <P>{suggestion.summary}</P>}
      <div className="flex items-baseline justify-between gap-2 text-label">
        <span className="text-ink-sub">후보 {candidates.length}개</span>
        {best?.totalAmount != null && <span className="num font-bold text-woori-deep">{won(Number(best.totalAmount))}원부터</span>}
      </div>
    </Card>
  )
}
