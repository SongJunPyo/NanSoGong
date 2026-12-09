import { useEffect, useState } from 'react'
import { useLocation, useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, ButtonRow, Card, H1, P, Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { EmptyState } from '@/components/ui/empty-state'
import { Sheet, SheetRadioList } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import {
  BATCH_PATH, REJECT_REASONS, autoAlternativeNotice, canSearchAlternatives, candidateView, jobFailText, jobView, pickedCandidate, readBatchAltJobs, readBatchPicks,
  saveBatchAltJob, saveBatchPick,
} from '@/features/purchase/suggestionModel'
import { CandidateCard, EditSheet } from '@/features/purchase/components/SuggestionCandidates'
import { useCandidateNames, useDecideSuggestion, usePurchaseSuggestion, useSearchAlternatives, useSuggestionJob } from '@/features/purchase/suggestionQueries'
import { SUGGESTION_LIST } from '@/features/purchase/useBackToList'
import { useInventoryItem } from '@/features/inventory/queries'
import { useAiSheetOpen } from '@/store/useAiJobNoticeStore'

const OPEN = ['PENDING', 'ON_HOLD']
const storage = () => (typeof window === 'undefined' ? null : window.sessionStorage)

/**
 * 24-7 발주 수정 — 한 번에 주문하기(24-6)의 [발주 수정]. 발주 제안 상세(24-1)와 다른 화면이다: 여기서는 승인하지 않는다
 *   승인은 한 번에 주문하기의 [N개 승인하고 주문서 만들기] 한 곳에서만 한다 (바로 주문하기 · 묶어서 주문하기를 두지 않는다)
 *   [이 후보로 정하기] → 고른 후보를 sessionStorage 에 남기고(saveBatchPick) 묶음으로 돌아간다. 서버에 저장하지 않는다
 *   [수량 고치기] → 새 버전 (POST …/edits). 고른 후보가 새 버전에도 있으면 그 번호로 옮겨 남기고 묶음으로 돌아간다
 *   [대안 추천 받기] (주 거래처 추천에서만, canSearchAlternatives) → 이 화면에 그대로 있으며 찾는 중을 보여 준다 (POST …/alternatives)
 *     다 찾으면 대안이 붙은 새 버전으로 이 화면을 바꿔 넣어 후보를 바로 비교 · 고르게 한다. 못 찾으면 원래 추천 그대로 + 안내
 *     작업 번호는 sessionStorage 에도 남긴다(saveBatchAltJob): 찾는 중에 묶음으로 돌아가도 그 품목을 찾는 중으로 보고 주문을 막는다
 *   [보류] → 묶음에서 체크가 풀린 채 남는다 · [반려] → 묶음에서 빠진다 (반려한 제안)
 *   묶음에서 왔으면(state.fromBatch) 돌아가기는 기록을 되돌리고, 주소로 바로 왔으면 발주 현황 [검토 대기]로
 */
export default function SuggestionBatchItemPage() {
  const { suggestionId } = useParams()
  const location = useLocation()
  const suggestion = usePurchaseSuggestion(suggestionId)
  const fromBatch = Boolean(location.state?.fromBatch)

  return (
    <Screen title="발주 수정" backTo={fromBatch ? -1 : SUGGESTION_LIST}>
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
  const location = useLocation()
  const back = () => (fromBatch ? navigate(-1) : navigate(SUGGESTION_LIST, { replace: true }))
  const names = useCandidateNames()
  const decide = useDecideSuggestion()
  const itemId = suggestion.payload?.itemId
  // 대안 탐색: 이 품목에 남은 작업이 있으면 이어서 본다. 이 화면에서 찾는 중을 본 작업만 결과로 옮긴다
  //   (예전에 끝난 작업의 새 버전으로 옮기면, 그 뒤 수량을 고친 더 새 버전을 두고 옛 버전으로 가게 된다)
  const alternatives = useSearchAlternatives()
  const [altJobId, setAltJobId] = useState(() => readBatchAltJobs(storage())[String(itemId)]?.jobId ?? null)
  const [watching, setWatching] = useState(false)
  const altJob = useSuggestionJob(altJobId)
  const altView = !altJobId ? null : altJob.isError ? { state: 'failed', errorCode: null } : jobView(altJob.data)
  const altRunning = altView?.state === 'running'
  useAiSheetOpen(`PURCHASE:${altJobId}`, Boolean(altJobId) && watching)
  // 찾는 중을 한 번이라도 봤으면 이 화면이 결과를 이어받는다 (그리는 중에 맞춘다: React 의 '이전 값에 맞춰 상태 바꾸기')
  if (altRunning && !watching) setWatching(true)
  useEffect(() => {
    if (!watching || altView?.state !== 'done' || altView.suggestionId === suggestion.suggestionId) return
    toast('대안을 찾았어요. 후보를 비교해 골라 주세요', { tone: 'success' })
    navigate(`${BATCH_PATH}/${altView.suggestionId}`, { replace: true, state: location.state })
  }, [watching, altView?.state, altView?.suggestionId, suggestion.suggestionId, navigate, location.state])
  const searchAlternatives = () =>
    alternatives.mutate(suggestion.suggestionId, {
      onSuccess: (job) => {
        saveBatchAltJob(storage(), itemId, job.jobId, suggestion.suggestionId)
        setAltJobId(job.jobId)
        setWatching(true)
      },
      onError: (error) => toast(error.message, { tone: 'error' }),
    })
  const busy = decide.isPending || alternatives.isPending || altRunning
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

      {altRunning ? (
        <Card tone="line">
          <div role="status" className="flex items-center gap-3">
            <span className="size-5 shrink-0 animate-spin rounded-full border-2 border-woori-tint border-t-woori-deep" aria-hidden="true" />
            <div className="flex flex-col gap-0.5">
              <span className="text-label font-bold text-ink">대신 살 다른 상품을 찾고 있어요</span>
              <span className="text-caption text-ink-sub">다 찾으면 이 화면에 후보가 붙어요. 그동안 한 번에 주문하기는 이 품목을 기다려요.</span>
            </div>
          </div>
        </Card>
      ) : (
        <>
          {watching && altView?.state === 'failed' && (
            <Card tone="amber">
              <P tone="ink">{jobFailText(altView.errorCode, { alternatives: true }).title}</P>
              <P small>{jobFailText(altView.errorCode, { alternatives: true }).description}</P>
            </Card>
          )}
          {canSearchAlternatives(suggestion) && (
            <Card tone="line">
              <P small>주 거래처 추천 말고 다른 상품도 찾아볼까요? AI가 대신 살 상품을 최대 2개 더 찾아 이 화면에서 비교할 수 있게 해 드려요.</P>
              <ButtonLoading variant="outline" loading={alternatives.isPending} loadingText="찾기 시작하고 있어요" disabled={busy} onClick={searchAlternatives}>
                대안 추천 받기
              </ButtonLoading>
            </Card>
          )}
        </>
      )}

      {views.length > 0 && (
        <Button disabled={!chosen || busy} onClick={choose}>
          {chosen ? `${chosen.place} 후보로 정하기` : '후보를 골라 주세요'}
        </Button>
      )}
      <ButtonRow>
        {views.length > 0 && (
          <Button variant="outline" disabled={busy} onClick={() => setEditing(true)}>
            수량 고치기
          </Button>
        )}
        <Button variant="secondary" disabled={busy || suggestion.status === 'ON_HOLD'} onClick={hold}>
          {decide.isPending && decide.variables?.decision === 'ON_HOLD' ? '보류하고 있어요' : '보류'}
        </Button>
        <Button variant="secondary" disabled={busy} onClick={() => setRejecting(true)}>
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
