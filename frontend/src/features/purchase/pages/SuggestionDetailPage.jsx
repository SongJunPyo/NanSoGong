import { useState } from 'react'
import { useLocation, useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, ButtonRow, Card, Divider, H1, KV, P, Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { EmptyState } from '@/components/ui/empty-state'
import { Sheet, SheetRadioList } from '@/components/ui/sheet'
import { QuantityInput } from '@/components/ui/quantity-input'
import { InlineError } from '@/components/ui/inline-error'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { eulReul } from '@/features/purchase/channels'
import {
  EDIT_REASONS, REJECT_REASONS, arrivalText, autoAlternativeNotice, canSearchAlternatives, candidateView, editLines, manualApproveText, manualLines, queuedCompanions,
} from '@/features/purchase/suggestionModel'
import { ManualContactSheet, ManualResultSheet } from '@/features/purchase/components/ManualOrderSheets'
import {
  useCandidateNames, useCreateCheckout, useDecideSuggestion, useEditSuggestion, useOrderQueues, usePurchaseSuggestion, useRegenerateSuggestion, useSearchAlternatives,
} from '@/features/purchase/suggestionQueries'
import { SUGGESTION_LIST, useBackToList } from '@/features/purchase/useBackToList'
import { useInventoryItem } from '@/features/inventory/queries'

const OPEN = ['PENDING', 'ON_HOLD']
const MALL_SETTINGS = '/settings/integrations/malls'
const CLOSED_TEXT = {
  APPROVED: '승인한 제안이에요. 주문 대기에서 이어서 진행해 주세요.',
  REJECTED: '반려한 제안이에요.',
  SUPERSEDED: '고치거나 다시 추천받아 새 버전이 생겼어요. 발주 현황 [검토 대기]에서 새 버전을 열어 주세요.',
  EXPIRED: '부족이 풀려 끝난 제안이에요.',
}

/**
 * 24-1 발주 제안 (UF-12 5 ~ 6단계, #466 · #463) — 품목 하나의 후보(지정 상품 또는 대안 최대 2개) 중 하나를 골라 승인
 *   후보마다 단가 · 배송비 · 총액 · 도착일 · 대안 사유. 금액은 서버 계산 그대로 (첫 후보 = 가장 싼 후보 = 추천)
 *   [수량 고치기] → 이유와 함께 새 버전 (POST …/edits, 25 발주 조건 수정을 대신한다)
 *   [다시 추천받기] → 같은 품목 · 주 거래처로 다시 찾는다 (POST …/regenerations). 도착 예정일이 지난 묵은 제안은 승인이 거절되므로 이걸로 새로 받는다
 *     AI 작업이면 찾는 중 화면(24-2)으로, 단골 가게는 바로 만든 새 버전으로 바꾼다. 못 찾으면 이 제안은 그대로 남는다
 *   쇼핑몰 후보 승인은 두 가지. 보류 · 반려는 후보를 보지 않는다
 *     [바로 주문하기] → 승인 뒤 그 쇼핑몰 주문 대기로 바로 [주문서 만들기](#408) → 결제 화면(24-4). 먼저 담아 둔 품목도 같은 주문서로 같이 나간다
 *       주문서 만들기가 실패해도 승인은 남는다 (품목은 주문 대기에): 쇼핑몰 연결 필요면 연결 화면, 그 밖은 주문 대기(24-3)로
 *     [묶어서 주문하기] → 승인만 하고 주문 대기(24-3)로. 다 모은 뒤 거기서 [주문서 만들기]
 *       한 번에 주문하기(24-6)의 [자세히]로 왔으면(state.fromBatch) 그 화면으로 돌아간다
 *   단골 가게 줄(#423, 상품 코드 없음): AI 없이 필요량으로 만든 제안. 금액을 모르면 수량만 보여 준다.
 *   [대안 추천 받기] (주 거래처 추천 = 단골 가게 줄 · 지정 상품에서만) → 대안 탐색 작업(24-2, ?alt=)
 *     → 찾으면 주 거래처 줄(첫 줄) + 대안 최대 2개(주 거래처 쇼핑몰의 다른 상품 · 제휴 쇼핑몰)의 새 버전으로 바뀐다
 *   자동 대안 제안(지정 상품 품절 · 가격 초과 · 도착 늦음 등)은 후보 위에 그 사유를 알린다 (그래서 [대안 추천 받기]가 없다)
 *   뒤로 가기 · 보류 · 반려 뒤 목록으로: useBackToList (목록에서 왔으면 기록을 되돌린다). 승인 뒤 화면은 이 화면을 바꿔 넣는다
 *     [승인하고 연락하기] → 그 가게 주문 대기에 모인 품목으로 연락 시트(전화 · 문자) → [주문했어요 · 결과 입력] → 발주 기록
 */
export default function SuggestionDetailPage() {
  const { suggestionId } = useParams()
  const suggestion = usePurchaseSuggestion(suggestionId)
  const list = useBackToList()

  return (
    <Screen title="발주 제안" backTo={list.backTo}>
      {suggestion.isPending ? (
        <p role="status" className="py-10 text-center text-label text-ink-sub">발주 제안을 불러오고 있어요</p>
      ) : suggestion.isError ? (
        <EmptyState kind="error" description={suggestion.error.message} action={<Button onClick={() => suggestion.refetch()}>다시 시도</Button>} />
      ) : suggestion.data.suggestionType !== 'PURCHASE' ? (
        <EmptyState kind="error" title="발주 제안이 아니에요" description="목록에서 다시 열어 주세요." action={<Button to={SUGGESTION_LIST}>검토 대기 보기</Button>} />
      ) : (
        <Detail key={suggestion.data.suggestionId} suggestion={suggestion.data} />
      )}
    </Screen>
  )
}

function Detail({ suggestion }) {
  const navigate = useNavigate()
  const location = useLocation()
  const fromBatch = Boolean(location.state?.fromBatch) // 한 번에 주문하기(24-6)의 [자세히]로 왔는지
  const list = useBackToList()
  // 승인하면 이 제안은 끝나므로, 다음 화면을 이 화면 자리에 넣어 뒤로 가기로 끝난 제안에 돌아오지 않게 한다
  const leave = (to) => navigate(to, { replace: true, state: list.state })
  const names = useCandidateNames()
  const decide = useDecideSuggestion()
  const alternatives = useSearchAlternatives()
  const regenerate = useRegenerateSuggestion()
  const queues = useOrderQueues()
  const createCheckout = useCreateCheckout()
  const busy = decide.isPending || alternatives.isPending || regenerate.isPending || createCheckout.isPending
  const candidates = suggestion.payload?.candidates ?? []
  const views = candidates.map((candidate) => candidateView(candidate, names))
  // 단골 가게 줄 수량은 품목의 구매 단위(팩 · 박스)다. 요약 문장(서버)과 같은 단위를 쓴다 (설정이 없으면 개, 품목을 못 읽었으면 단위를 비운다)
  const item = useInventoryItem(suggestion.payload?.itemId).data
  const purchaseUnit = item ? item.purchaseUnit || '개' : ''
  const [picked, setPicked] = useState(views[0]?.id ?? null)
  const [editing, setEditing] = useState(false)
  const [rejecting, setRejecting] = useState(false)
  const [rejectReason, setRejectReason] = useState('')
  const [manual, setManual] = useState(null) // 단골 가게 승인 뒤 { step: 'contact' | 'result', order, supplierName, contact }
  const [approveMode, setApproveMode] = useState(null) // 누른 승인 버튼: 'now' 바로 주문하기 · 'bundle' 묶어서 주문하기 · 'single' 단골 가게
  const open = OPEN.includes(suggestion.status)
  const notice = autoAlternativeNotice(suggestion)
  const chosen = views.find((view) => view.id === picked)
  const mallChosen = Boolean(chosen) && !chosen.manual
  // 바로 주문하기: 승인하면 제안을 다시 읽어 '승인함'이 되지만, 주문서를 요청하는 동안은 버튼(진행 표시)을 그대로 둔다
  const showActions = open || createCheckout.isPending
  const companions = queuedCompanions(queues.data, chosen, suggestion.payload?.itemId ?? null)
  // 찾는 중 화면에 보여 줄 품목 이름: 단골 가게 줄은 품목 이름, 쇼핑몰 추천은 제목("{품목} 발주")에서
  const itemName = views.find((view) => view.manual)?.productName ?? suggestion.title?.replace(/ 발주$/, '')
  // 단골 가게 다시 계산은 단골 가게 줄 하나만 새로 만든다 → 이미 찾은 대안이 있으면 버리게 되므로 그때는 버튼을 두지 않는다
  const canRegenerate = !(views.some((view) => view.manual) && views.length > 1)

  const send = (body, done) =>
    decide.mutate(
      { suggestionId: suggestion.suggestionId, ...body },
      { onSuccess: done, onError: (error) => toast(error.message, { tone: 'error' }) },
    )

  const approve = (mode) => {
    setApproveMode(mode)
    send({ decision: 'APPROVED', candidateId: picked }, (result) => {
      if (chosen.manual) {
        // 단골 가게: 승인 직후 연락 시트 (주문 대기에 지금까지 모인 품목 전체로 연락한다)
        setManual({ step: 'contact', order: result.purchaseOrder, supplierName: chosen.place, contact: chosen.contact })
        return
      }
      const order = result.purchaseOrder
      const browser = order?.orderMethod === 'BROWSER'
      if (mode === 'now' && browser) {
        orderNow(order.id)
        return
      }
      if (fromBatch && browser) {
        // 한 번에 주문하기(24-6)에서 왔으면 그 화면으로 돌아간다. 담은 품목은 같은 쇼핑몰 주문서에 함께 담긴다
        toast(`${chosen.place} 주문 대기에 담았어요. 한 번에 주문할 때 함께 주문돼요`, { tone: 'success' })
        navigate(-1)
        return
      }
      if (result.supplierCreated) toast(`${eulReul(chosen.place)} 거래처로 추가했어요. 주문서를 만들려면 쇼핑몰 연결이 필요해요`, { tone: 'info' })
      else toast(browser ? `${chosen.place} 주문 대기에 담았어요. 다 모으면 [주문서 만들기]를 눌러 주세요` : '승인했어요. 거래처로 주문을 보내요', { tone: 'success' })
      leave(browser ? '/orders/queue' : '/orders')
    })
  }
  // 바로 주문하기: 승인으로 담긴 주문 대기를 바로 주문서로. 실패해도 승인은 그대로라 품목은 주문 대기에 남는다
  const orderNow = (purchaseOrderId) =>
    createCheckout.mutate(purchaseOrderId, {
      onSuccess: () => leave(`/orders/checkout?order=${purchaseOrderId}`),
      onError: (error) => {
        if (error.code === 'MALL_AUTH_REQUIRED') {
          toast(`${chosen.place} 주문 대기에 담았어요. 주문하려면 쇼핑몰 연결이 필요해요`, { tone: 'info' })
          leave(MALL_SETTINGS)
          return
        }
        toast(`승인은 됐지만 주문서를 만들지 못했어요. ${error.message} 주문 대기에서 [주문서 만들기]를 다시 눌러 주세요`, { tone: 'error' })
        leave('/orders/queue')
      },
    })
  // 대안 탐색: 이 화면을 찾는 중 화면으로 바꾼다. 찾으면 그 화면이 새 버전으로, 못 찾으면 이 제안으로 돌아오게 한다
  const searchAlternatives = () =>
    alternatives.mutate(suggestion.suggestionId, {
      onSuccess: (job) => {
        leave(`/orders/recommendation/jobs/${job.jobId}?${new URLSearchParams({ ...(itemName ? { item: itemName } : {}), alt: String(suggestion.suggestionId) })}`)
      },
      onError: (error) => toast(error.message, { tone: 'error' }),
    })
  // 다시 추천받기: AI 작업이면 찾는 중 화면, 단골 가게는 새 버전으로 이 화면을 바꾼다
  const regenerateNow = () =>
    regenerate.mutate(suggestion.suggestionId, {
      onSuccess: (result) => {
        if (result?.jobId) leave(`/orders/recommendation/jobs/${result.jobId}?${new URLSearchParams({ ...(itemName ? { item: itemName } : {}), base: String(suggestion.suggestionId) })}`)
        else {
          toast('지금 필요량으로 다시 계산했어요', { tone: 'success' })
          leave(`/orders/recommendation/${result.suggestionId}`)
        }
      },
      onError: (error) => toast(error.message, { tone: 'error' }),
    })
  const hold = () =>
    send({ decision: 'ON_HOLD' }, () => {
      toast('보류했어요. 발주 현황 [검토 대기]에서 다시 볼 수 있어요', { tone: 'info' })
      list.goList()
    })
  const reject = () =>
    send({ decision: 'REJECTED', reason: rejectReason }, () => {
      setRejecting(false)
      toast('반려했어요', { tone: 'info' })
      list.goList()
    })

  return (
    <>
      <div className="flex flex-col gap-2">
        <div className="flex flex-wrap items-center gap-1.5">
          {suggestion.status === 'ON_HOLD' && <Pill tone="amber">보류 중</Pill>}
          {suggestion.changeSource === 'OWNER_EDITED' && <Pill tone="gray">수량 고침</Pill>}
          {suggestion.changeSource === 'SYSTEM_GENERATED' && <Pill tone="gray">필요량으로 계산</Pill>}
          {suggestion.version > 1 && <Pill tone="gray">{suggestion.version}번째 버전</Pill>}
        </div>
        <H1>{suggestion.title}</H1>
        {suggestion.summary && <P tone="ink">{suggestion.summary}</P>}
      </div>

      {!showActions && (
        <Card tone="amber">
          <P tone="ink">{CLOSED_TEXT[suggestion.status] ?? '이미 끝난 제안이에요.'}</P>
          {suggestion.status === 'APPROVED' && <Button to="/orders/queue">주문 대기 보기</Button>}
        </Card>
      )}

      {notice && (
        <Card tone="amber">
          <P tone="ink">{notice.text}</P>
        </Card>
      )}

      <div role="radiogroup" aria-label="살 곳 고르기" className="flex flex-col gap-3">
        {views.map((view, index) => (
          <CandidateCard key={view.id} view={view} purchaseUnit={purchaseUnit} recommended={index === 0} selected={picked === view.id} disabled={!open} onSelect={() => setPicked(view.id)} />
        ))}
      </div>
      {canSearchAlternatives(suggestion) && (
        <Card tone="line">
          <P small>주 거래처 추천 말고 다른 상품도 찾아볼까요? AI가 대신 살 상품을 최대 2개 더 찾아 드려요.</P>
          <ButtonLoading variant="outline" loading={alternatives.isPending} loadingText="찾기 시작하고 있어요" disabled={busy} onClick={searchAlternatives}>
            대안 추천 받기
          </ButtonLoading>
        </Card>
      )}
      {views.length === 0 && <EmptyState kind="no-results" title="후보가 없어요" description="품목 화면에서 다시 [발주 추천 받기]를 눌러 주세요." />}

      {showActions && views.length > 0 && (
        <>
          <ButtonRow>
            <Button variant="outline" disabled={busy} onClick={() => setEditing(true)}>
              수량 고치기
            </Button>
            {canRegenerate && (
              <ButtonLoading variant="outline" loading={regenerate.isPending} loadingText="다시 찾고 있어요" disabled={busy} onClick={regenerateNow}>
                다시 추천받기
              </ButtonLoading>
            )}
          </ButtonRow>
          {mallChosen ? (
            <>
              {companions.length > 0 && <P small>{chosen.place} 주문 대기의 {companions.join(' · ')}도 함께 주문돼요.</P>}
              <ButtonLoading
                loading={approveMode === 'now' && (decide.isPending || createCheckout.isPending)}
                loadingText={createCheckout.isPending ? '주문서를 요청하고 있어요' : '승인하고 있어요'}
                disabled={busy}
                onClick={() => approve('now')}
              >
                {companions.length > 0 || chosen.total === null ? '바로 주문하기' : `바로 주문하기 · ${won(chosen.total)}원`}
              </ButtonLoading>
              <ButtonLoading variant="outline" loading={approveMode === 'bundle' && decide.isPending} loadingText="승인하고 있어요" disabled={busy} onClick={() => approve('bundle')}>
                묶어서 주문하기
              </ButtonLoading>
              <P small>묶어서 주문하면 주문 대기에 모았다가 [주문서 만들기]로 한 번에 주문해요. 결제는 쇼핑몰 화면에서 직접 해요.</P>
            </>
          ) : (
            <ButtonLoading loading={decide.isPending && decide.variables?.decision === 'APPROVED'} loadingText="승인하고 있어요" disabled={!chosen || busy} onClick={() => approve('single')}>
              {!chosen ? '후보를 골라 주세요' : manualApproveText(chosen)}
            </ButtonLoading>
          )}
          <ButtonRow>
            <Button variant="secondary" disabled={busy || suggestion.status === 'ON_HOLD'} onClick={hold}>
              보류
            </Button>
            <Button variant="secondary" disabled={busy} onClick={() => setRejecting(true)}>
              반려
            </Button>
          </ButtonRow>
        </>
      )}

      {editing && <EditSheet suggestion={suggestion} views={views} purchaseUnit={purchaseUnit} onClose={() => setEditing(false)} />}

      {manual && (
        <>
          <ManualContactSheet
            open={manual.step === 'contact'}
            supplierName={manual.supplierName}
            contact={manual.contact}
            lines={manualLines(manual.order)}
            onClose={() => {
              toast(`${manual.supplierName} 주문 대기에 담았어요. 연락한 뒤 결과를 입력해 주세요`, { tone: 'info' })
              leave('/orders/queue')
            }}
            onResult={() => setManual((prev) => ({ ...prev, step: 'result' }))}
          />
          <ManualResultSheet
            open={manual.step === 'result'}
            purchaseOrderId={manual.order?.id}
            supplierName={manual.supplierName}
            lines={manualLines(manual.order)}
            onClose={() => setManual((prev) => ({ ...prev, step: 'contact' }))}
            onDone={() => leave('/orders')}
          />
        </>
      )}

      <Sheet
        open={rejecting}
        onOpenChange={setRejecting}
        title="반려하는 이유를 알려주세요"
        description="다음 추천에 참고해요."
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

/** 후보 하나 — 누르면 고른다 (라디오) */
function CandidateCard({ view, purchaseUnit, recommended, selected, disabled, onSelect }) {
  return (
    <label
      className={`flex cursor-pointer flex-col gap-2 rounded-card border p-4 transition-colors ${
        selected ? 'border-woori-deep bg-woori-tint/40 ring-1 ring-woori-deep' : 'border-line bg-white'
      } ${disabled ? 'cursor-default opacity-80' : ''}`}
    >
      <input type="radio" name="candidate" value={view.id} checked={selected} disabled={disabled} onChange={onSelect} className="sr-only" />
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="text-label font-bold text-ink">{view.place}</span>
        {recommended && <Pill tone="blue">추천</Pill>}
        {view.altReason ? <Pill tone="gray">대안</Pill> : <Pill tone="gray">{view.manual ? '단골 가게' : '주 거래처'}</Pill>}
        {view.partner && <Pill tone="gray">새 쇼핑몰</Pill>}
      </div>
      <p className="text-body text-ink">{view.productName}</p>
      {view.sellerName && <p className="text-caption text-ink-sub">판매자 {view.sellerName}</p>}
      {view.altReason && <p className="rounded-input bg-warning-bg px-3 py-2 text-caption text-warning">{view.altReason}</p>}
      <Divider />
      {view.manual ? (
        <>
          <KV label="수량" value={`${view.qty.toLocaleString('ko-KR')}${purchaseUnit}`} />
          <KV label="예상 단가" value={view.unitPrice === null ? '산 적 없음 · 주문 뒤 입력' : `${won(view.unitPrice)}원 (지난 주문 기준)`} />
          {view.total !== null && (
            <div className="flex items-baseline justify-between">
              <span className="text-label font-bold text-ink">예상 금액</span>
              <span className="num text-h2 font-bold text-woori-deep">{won(view.total)}원</span>
            </div>
          )}
          <p className="text-caption text-ink-sub">단골 가게라 승인하면 전화 · 문자로 주문하고 실제 금액을 입력해요</p>
        </>
      ) : (
        <>
          <KV label="단가" value={view.unitPrice === null ? '—' : `${won(view.unitPrice)}원 × ${view.qty.toLocaleString('ko-KR')}개`} />
          <KV label="배송비" value={`${won(view.shippingFee)}원`} />
          <div className="flex items-baseline justify-between">
            <span className="text-label font-bold text-ink">총액</span>
            <span className="num text-h2 font-bold text-woori-deep">{view.total === null ? '—' : `${won(view.total)}원`}</span>
          </div>
        </>
      )}
      <p className="text-caption text-ink-sub">{arrivalText(view.expectedArrival)}</p>
    </label>
  )
}

/** 수량 고치기 — 후보마다 수량 + 이유 (OTHER 면 설명 필수). 저장하면 새 버전으로 옮긴다 */
function EditSheet({ suggestion, views, purchaseUnit, onClose }) {
  const navigate = useNavigate()
  const location = useLocation()
  const edit = useEditSuggestion()
  const [qty, setQty] = useState({})
  const [reason, setReason] = useState('')
  const [reasonText, setReasonText] = useState('')
  const candidates = suggestion.payload?.candidates ?? []

  let lines = null
  let error = ''
  try {
    lines = editLines(candidates, qty)
  } catch (e) {
    error = e.message
  }
  const needText = reason === 'OTHER' && !reasonText.trim()
  const canSave = Boolean(lines) && !error && reason && !needText

  const save = () =>
    edit.mutate(
      { suggestionId: suggestion.suggestionId, candidates: lines, reason, reasonText: reason === 'OTHER' ? reasonText.trim() : null },
      {
        onSuccess: (next) => {
          toast('수량을 고쳤어요. 금액을 다시 계산했어요', { tone: 'success' })
          onClose()
          navigate(`/orders/recommendation/${next.suggestionId}`, { replace: true, state: location.state })
        },
        onError: (e) => toast(e.message, { tone: 'error' }),
      },
    )

  return (
    <Sheet
      open
      onOpenChange={(open) => !open && onClose()}
      title="수량 고치기"
      description="금액은 고친 수량으로 다시 계산해요."
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <ButtonLoading loading={edit.isPending} loadingText="고치고 있어요" disabled={!canSave} onClick={save}>
            저장
          </ButtonLoading>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        {views.map((view) => {
          const id = `edit-qty-${view.id}`
          return (
            <div key={view.id} className="flex items-center gap-3">
              <label htmlFor={id} className="min-w-0 flex-1 text-label text-ink">
                <span className="block font-bold">{view.place}</span>
                <span className="block truncate text-caption text-ink-sub">{view.productName}</span>
              </label>
              <QuantityInput id={id} value={qty[view.id] ?? view.qty} onChange={(value) => setQty((prev) => ({ ...prev, [view.id]: value }))} min={1} unit={view.manual ? purchaseUnit : '개'} invalid={Boolean(error)} errorId="edit-qty-error" />
            </div>
          )
        })}
        <InlineError id="edit-qty-error">{error}</InlineError>
        <p className="text-label font-bold text-ink">고친 이유</p>
        <SheetRadioList name="edit-reason" options={EDIT_REASONS} value={reason} onChange={setReason} />
        {reason === 'OTHER' && (
          <label className="flex flex-col gap-2">
            <span className="text-caption text-ink-sub">이유를 적어 주세요</span>
            <input
              value={reasonText}
              onChange={(e) => setReasonText(e.target.value)}
              maxLength={400}
              className="h-11 w-full rounded-input bg-surface-muted px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue"
            />
          </label>
        )}
      </div>
    </Sheet>
  )
}
