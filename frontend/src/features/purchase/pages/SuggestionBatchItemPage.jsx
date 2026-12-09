import { useState } from 'react'
import { useLocation, useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, ButtonRow, Card, H1, P, Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { EmptyState } from '@/components/ui/empty-state'
import { Sheet, SheetRadioList } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import { REJECT_REASONS, autoAlternativeNotice, candidateView, pickedCandidate, readBatchPicks, saveBatchPick } from '@/features/purchase/suggestionModel'
import { CandidateCard, EditSheet } from '@/features/purchase/components/SuggestionCandidates'
import { useCandidateNames, useDecideSuggestion, usePurchaseSuggestion } from '@/features/purchase/suggestionQueries'
import { SUGGESTION_LIST } from '@/features/purchase/useBackToList'
import { useInventoryItem } from '@/features/inventory/queries'

const OPEN = ['PENDING', 'ON_HOLD']
const storage = () => (typeof window === 'undefined' ? null : window.sessionStorage)

/**
 * 24-7 품목 손보기 — 한 번에 주문하기(24-6)의 [자세히]. 발주 제안 상세(24-1)와 다른 화면이다: 여기서는 승인하지 않는다
 *   승인은 한 번에 주문하기의 [N개 승인하고 주문서 만들기] 한 곳에서만 한다 (바로 주문하기 · 묶어서 주문하기를 두지 않는다)
 *   [이 후보로 정하기] → 고른 후보를 sessionStorage 에 남기고(saveBatchPick) 묶음으로 돌아간다. 서버에 저장하지 않는다
 *   [수량 고치기] → 새 버전 (POST …/edits). 고른 후보가 새 버전에도 있으면 그 번호로 옮겨 남기고 묶음으로 돌아간다
 *   [보류] → 묶음에서 체크가 풀린 채 남는다 · [반려] → 묶음에서 빠진다 (반려한 제안)
 *   묶음에서 왔으면(state.fromBatch) 돌아가기는 기록을 되돌리고, 주소로 바로 왔으면 발주 현황 [검토 대기]로
 */
export default function SuggestionBatchItemPage() {
  const { suggestionId } = useParams()
  const location = useLocation()
  const suggestion = usePurchaseSuggestion(suggestionId)
  const fromBatch = Boolean(location.state?.fromBatch)

  return (
    <Screen title="품목 손보기" backTo={fromBatch ? -1 : SUGGESTION_LIST}>
      {suggestion.isPending ? (
        <p role="status" className="py-10 text-center text-label text-ink-sub">발주 제안을 불러오고 있어요</p>
      ) : suggestion.isError ? (
        <EmptyState kind="error" description={suggestion.error.message} action={<Button onClick={() => suggestion.refetch()}>다시 시도</Button>} />
      ) : suggestion.data.suggestionType !== 'PURCHASE' || !OPEN.includes(suggestion.data.status) ? (
        <EmptyState kind="done" title="이미 끝난 제안이에요" description="한 번에 주문하기로 돌아가 다른 품목을 확인해 주세요." action={<BackButton fromBatch={fromBatch}>돌아가기</BackButton>} />
      ) : (
        <Item key={suggestion.data.suggestionId} suggestion={suggestion.data} fromBatch={fromBatch} />
      )}
    </Screen>
  )
}

function BackButton({ fromBatch, children }) {
  const navigate = useNavigate()
  return <Button onClick={() => (fromBatch ? navigate(-1) : navigate(SUGGESTION_LIST, { replace: true }))}>{children}</Button>
}

function Item({ suggestion, fromBatch }) {
  const navigate = useNavigate()
  const back = () => (fromBatch ? navigate(-1) : navigate(SUGGESTION_LIST, { replace: true }))
  const names = useCandidateNames()
  const decide = useDecideSuggestion()
  const candidates = suggestion.payload?.candidates ?? []
  const views = candidates.map((candidate) => candidateView(candidate, names))
  const item = useInventoryItem(suggestion.payload?.itemId).data
  const purchaseUnit = item ? item.purchaseUnit || '개' : ''
  const [picked, setPicked] = useState(() => pickedCandidate(suggestion, readBatchPicks(storage()))?.candidateId ?? null)
  const [editing, setEditing] = useState(false)
  const [rejecting, setRejecting] = useState(false)
  const [rejectReason, setRejectReason] = useState('')
  const notice = autoAlternativeNotice(suggestion)
  const chosen = views.find((view) => view.id === picked)

  const choose = () => {
    saveBatchPick(storage(), suggestion.suggestionId, picked)
    toast(`${chosen.place} 후보로 정했어요`, { tone: 'success' })
    back()
  }
  const send = (body, done) =>
    decide.mutate({ suggestionId: suggestion.suggestionId, ...body }, { onSuccess: done, onError: (error) => toast(error.message, { tone: 'error' }) })
  const hold = () =>
    send({ decision: 'ON_HOLD' }, () => {
      toast('보류했어요. 이번 주문에서는 빠져요', { tone: 'info' })
      back()
    })
  const reject = () =>
    send({ decision: 'REJECTED', reason: rejectReason }, () => {
      setRejecting(false)
      toast('반려했어요', { tone: 'info' })
      back()
    })
  // 수량을 고치면 새 버전이 생긴다: 고른 후보가 새 버전에도 있으면 남기고, 묶음은 품목 번호로 새 버전을 찾는다
  const saved = (next) => {
    if ((next?.payload?.candidates ?? []).some((candidate) => candidate.candidateId === picked)) saveBatchPick(storage(), next.suggestionId, picked)
    back()
  }

  return (
    <>
      <div className="flex flex-col gap-2">
        <div className="flex flex-wrap items-center gap-1.5">
          {suggestion.status === 'ON_HOLD' && <Pill tone="amber">보류 중</Pill>}
          {suggestion.changeSource === 'OWNER_EDITED' && <Pill tone="gray">수량 고침</Pill>}
        </div>
        <H1>{suggestion.title}</H1>
        {suggestion.summary && <P tone="ink">{suggestion.summary}</P>}
        <P small>여기서는 살 곳 · 수량만 정해요. 주문은 한 번에 주문하기 화면에서 다른 품목과 같이 해요.</P>
      </div>

      {notice && (
        <Card tone="amber">
          <P tone="ink">{notice.text}</P>
        </Card>
      )}

      <div role="radiogroup" aria-label="살 곳 고르기" className="flex flex-col gap-3">
        {views.map((view, index) => (
          <CandidateCard key={view.id} view={view} purchaseUnit={purchaseUnit} recommended={index === 0} selected={picked === view.id} onSelect={() => setPicked(view.id)} />
        ))}
      </div>
      {views.length === 0 && <EmptyState kind="no-results" title="후보가 없어요" description="반려하거나 품목 화면에서 다시 [발주 추천 받기]를 눌러 주세요." />}

      {views.length > 0 && (
        <Button disabled={!chosen || decide.isPending} onClick={choose}>
          {chosen ? `${chosen.place} 후보로 정하기` : '후보를 골라 주세요'}
        </Button>
      )}
      <ButtonRow>
        {views.length > 0 && (
          <Button variant="outline" disabled={decide.isPending} onClick={() => setEditing(true)}>
            수량 고치기
          </Button>
        )}
        <ButtonLoading variant="secondary" loading={decide.isPending && decide.variables?.decision === 'ON_HOLD'} loadingText="보류하고 있어요" disabled={decide.isPending || suggestion.status === 'ON_HOLD'} onClick={hold}>
          보류
        </ButtonLoading>
        <Button variant="secondary" disabled={decide.isPending} onClick={() => setRejecting(true)}>
          반려
        </Button>
      </ButtonRow>

      {editing && <EditSheet suggestion={suggestion} views={views} purchaseUnit={purchaseUnit} onClose={() => setEditing(false)} onSaved={saved} />}

      <Sheet
        open={rejecting}
        onOpenChange={setRejecting}
        title="반려하는 이유를 알려주세요"
        description="다음 추천에 참고해요. 반려한 품목은 이번 주문에서 빠져요."
        footer={
          <>
            <Button variant="outline" onClick={() => setRejecting(false)}>
              취소
            </Button>
            <ButtonLoading loading={decide.isPending} loadingText="반려하고 있어요" disabled={!rejectReason} onClick={reject}>
              반려하기
            </ButtonLoading>
          </>
        }
      >
        <SheetRadioList name="reject-reason" options={REJECT_REASONS} value={rejectReason} onChange={setRejectReason} />
      </Sheet>
    </>
  )
}
