import { useEffect, useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { ThumbsDown, ThumbsUp, X } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, ButtonRow, Card, Divider, Eyebrow, H1, H2, HeadRow, KV, P, Pill } from '@/components/common/ui'
import { won } from '@/lib/format'
import { channelOf, eulReul, shortName } from '@/features/purchase/channels'
import PriceCompareCard from '@/features/purchase/components/PriceCompareCard'
import SwipeToRemove from '@/features/purchase/components/SwipeToRemove'
import { useApproveRecommendation, useOrderRecommendation } from '@/features/purchase/queries'
import { pendingRecItems } from '@/features/purchase/approval'
import { recOrderPath } from '@/api/purchase'
import { itemNames } from '@/features/purchase/mock'
import { toast } from '@/components/ui/toast'
import { Tooltip } from '@/components/ui/tooltip'
import { ButtonLoading } from '@/components/ui/loading'
import { Sheet, SheetRadioList } from '@/components/ui/sheet'
import { EmptyState } from '@/components/ui/empty-state'
import { newId } from '@/utils/id'

// 18-1 반려 사유 화면과 같은 목록
const REJECT_REASONS = ['지금은 필요 없어요', '금액이 부담돼요', '시기가 안 맞아요', '직접 처리할게요', '추천이 틀렸어요', '기타']

// 목업의 배송비는 '3,000원' 같은 문자열이라 숫자로 바꾼다 (API 가 생기면 숫자로 받는다)
const toNumber = (v) => (typeof v === 'number' ? v : Number(String(v).replace(/[^\d]/g, '')) || 0)

/**
 * 24 발주 추천 (UF-12) — 품목마다 "앱에서 전송" 인지 "쿠팡에서 직접 주문" 인지 보여준다
 *   ?items=milk,bean : 누른 곳(홈 우유 카드 · 재고에서 고른 품목)의 품목만 담고 시작한다.
 *     나머지 추천 품목은 '함께 추천된 품목'에서 [담기] 로 더한다 (버튼에 적힌 금액과 화면 금액이 같게)
 *   승인은 품목마다 따로 기록된다: 이미 승인한 품목은 '이미 승인한 품목'에 발주 상세 링크로 보이고, 남은 품목만 승인할 수 있다
 */
export default function OrderRecommendationPage() {
  // 같은 화면에서 ?items= 만 바뀌어도(예: 알림 · 다른 링크로 다른 품목을 열 때) 담은 품목 · 요청 id 를 처음부터 다시 만든다
  //   그대로 두면 앞서 담았던 품목이 남아, 고르지 않은 품목까지 승인될 수 있다
  const [params] = useSearchParams()
  return <RecommendationScreen key={params.get('items') ?? ''} />
}

function RecommendationScreen() {
  const { data: r } = useOrderRecommendation()
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const focus = params.get('items')?.split(',').filter(Boolean) ?? null
  // 사장님이 뺀 품목 id — 주소로 품목을 정해 왔으면 그 밖의 추천 품목은 처음부터 빼 둔다
  const [removed, setRemoved] = useState(() => (focus ? r.items.filter((it) => !focus.includes(it.id)).map((it) => it.id) : []))
  const approveMutation = useApproveRecommendation()
  const [requestId] = useState(() => newId()) // 두 번 눌러도 발주는 한 번만 (api/purchase.js)
  const sending = approveMutation.isPending
  const [rejectOpen, setRejectOpen] = useState(false)
  const [reason, setReason] = useState(null) // 미리 고르지 않는다
  const [feedback, setFeedback] = useState(null) // 'up' | 'down'
  const { hash } = useLocation()

  // 홈 배너의 [근거 보기] (#basis) 로 들어오면 산출 근거로 바로 내려간다
  useEffect(() => {
    if (hash === '#basis') document.getElementById('basis')?.scrollIntoView({ block: 'start', behavior: 'smooth' })
  }, [hash])

  const pending = pendingRecItems(r) // 아직 승인하지 않은 품목만 담고 · 승인할 수 있다
  const approvedItems = r.items.filter((it) => r.approvedIds.includes(it.id))
  const items = pending.filter((it) => !removed.includes(it.id))
  const linkItems = items.filter((it) => channelOf(it).kind === 'link')
  const subtotal = items.reduce((sum, it) => sum + it.price, 0)
  const shipping = items.length > 0 ? toNumber(r.shipping) : 0
  const total = subtotal + shipping

  // 되돌릴 수 있는 일 → [되돌리기] 가 붙은 토스트 (앱 스낵바 / 웹 오른쪽 위)
  const remove = (it) => {
    setRemoved((ids) => [...ids, it.id])
    toast(`${eulReul(shortName(it.product))} 뺐어요`, {
      undo: () => setRemoved((ids) => ids.filter((id) => id !== it.id)),
    })
  }

  // 승인하면 발주 현황으로 — 방금 만든 발주가 맨 위에 보인다 (예전 발주 상세로 가지 않게)
  const approve = () => {
    approveMutation.mutate(
      { requestId, itemIds: items.map((it) => it.id) },
      {
        onSuccess: () => {
          toast(`${items.length}개 품목 발주를 올렸어요`)
          // 쿠팡 등 직접 주문할 품목이 있으면 '실패·확인 필요' 탭으로 — 사장님이 이어서 주문해야 하는 발주가 바로 보이게
          navigate(linkItems.length ? '/orders?tab=issue' : '/orders')
        },
        onError: (err) => toast(err.message, { tone: 'error' }),
      },
    )
  }
  const notPicked = pending.filter((it) => removed.includes(it.id))
  // 재고에서 골랐지만 이번 AI 추천에 없는 품목 — 조용히 빠지지 않게 알려 준다
  const notInRec = (focus ?? []).filter((id) => !r.items.some((it) => it.id === id)).map((id) => itemNames[id] ?? id)
  const add = (it) => setRemoved((ids) => ids.filter((id) => id !== it.id))

  // 모든 품목을 승인한 추천 — 다시 들어와도 승인 버튼을 보여 주지 않는다 (같은 발주를 또 보내지 않게)
  if (r.status === 'approved') {
    const approved = approvedItems
    return (
      <Screen title="발주 추천">
        <Eyebrow>AI 추천 · 승인 완료</Eyebrow>
        <H1>{`이미 승인한\n발주예요`}</H1>
        <Card tone="line">
          {approved.map((it, i) => (
            <div key={it.id} className="flex flex-col gap-2.5">
              {i > 0 && <Divider />}
              <div className="flex items-center gap-2 py-1">
                <span className="text-body font-bold text-ink">
                  {it.product} × {it.qty.toLocaleString('ko-KR')}
                </span>
                <span className="num ml-auto text-body font-bold text-ink">{won(it.price)}원</span>
              </div>
              <Button variant="text" to={recOrderPath(it.id)}>
                발주 상세 보기 ›
              </Button>
            </div>
          ))}
        </Card>
        <P tone="mute" small>
          진행 상황은 발주 현황에서 볼 수 있어요. 새 추천이 생기면 홈에서 알려 드려요.
        </P>
        <Button to="/orders">발주 현황 보기</Button>
      </Screen>
    )
  }

  const reject = () => {
    setRejectOpen(false)
    toast('발주 추천을 반려했어요')
    navigate('/orders')
  }

  const sendFeedback = (v) => {
    setFeedback(v)
    toast('의견을 남겼어요. 다음 추천에 반영할게요')
  }

  return (
    <Screen title="발주 추천">
      <Eyebrow>{r.status === 'partial' ? `AI 추천 · ${approvedItems.length}개 품목 승인함` : 'AI 추천 · 승인 대기'}</Eyebrow>
      <H1>{items.length > 0 ? `${items.length}개 품목을\n발주할까요?` : '발주할 품목이 없어요'}</H1>

      {items.length === 0 ? (
        <EmptyState
          kind="no-filter"
          title={removed.some((id) => pending.some((it) => it.id === id)) ? '모든 품목을 뺐어요' : '골라 온 품목은 이미 승인했어요'}
          description="아래 '함께 추천된 품목'에서 남은 품목을 담을 수 있어요."
          compact
        />
      ) : (
        <Card tone="line">
          <P small tone="mute">
            <span className="lg:hidden">빼고 싶은 품목은 왼쪽으로 밀거나 ✕ 를 눌러요.</span>
            <span className="hidden lg:inline">빼고 싶은 품목은 ✕ 를 눌러요.</span>
          </P>
          {items.map((it, i) => {
            const ch = channelOf(it)
            return (
              <div key={it.id} className="flex flex-col gap-2.5">
                {i > 0 && <Divider />}
                <SwipeToRemove onRemove={() => remove(it)}>
                  <div className="flex items-center gap-2 py-1">
                    <div className="flex flex-col gap-1">
                      <span className="text-body font-bold text-ink">
                        {it.product} × {it.qty.toLocaleString('ko-KR')}
                      </span>
                      <span className="text-[13px] text-ink-sub">
                        {it.supplier} · {it.arrive} 도착
                      </span>
                      <span>
                        {ch.kind === 'api' ? (
                          <Pill tone="ok">앱에서 바로 전송</Pill>
                        ) : (
                          <Pill tone="amber">{ch.label}에서 직접 주문</Pill>
                        )}
                      </span>
                    </div>
                    <span className="num ml-auto self-start text-body font-bold text-ink">{won(it.price)}원</span>
                    <button
                      type="button"
                      aria-label={`${it.product} 빼기`}
                      onClick={() => remove(it)}
                      className="-mr-1 self-start rounded-md p-1.5 text-ink-mute hover:bg-surface-muted hover:text-ink"
                    >
                      <X size={18} />
                    </button>
                  </div>
                </SwipeToRemove>
              </div>
            )
          })}
        </Card>
      )}

      {/* 일부만 승인한 추천 — 승인한 품목은 다시 보내지 않고 발주 상세로 잇는다 */}
      {approvedItems.length > 0 && (
        <Card tone="line">
          <H2>이미 승인한 품목 {approvedItems.length}개</H2>
          {approvedItems.map((it) => (
            <div key={it.id} className="flex items-center gap-2">
              <span className="min-w-0 flex-1 text-label text-ink">
                {it.product} × {it.qty.toLocaleString('ko-KR')}
                <span className="num ml-1.5 text-ink-sub">{won(it.price)}원</span>
              </span>
              <Button variant="text" to={recOrderPath(it.id)}>
                발주 상세 ›
              </Button>
            </div>
          ))}
        </Card>
      )}

      {notInRec.length > 0 && (
        <Card tone="amber">
          <P tone="ink">
            이번 AI 추천에 없는 품목 · <b>{notInRec.join(', ')}</b>
            <br />
            필요하면 발주 현황에서 직접 주문해 주세요.
          </P>
        </Card>
      )}

      {/* 함께 추천된 품목 — 주소로 품목을 정해 왔거나 ✕ 로 뺀 품목. [담기] 로 다시 더한다 */}
      {notPicked.length > 0 && (
        <Card tone="line">
          <H2>함께 추천된 품목 {notPicked.length}개</H2>
          {notPicked.map((it) => (
            <div key={it.id} className="flex items-center gap-2">
              <span className="min-w-0 flex-1 text-label text-ink">
                {it.product} × {it.qty.toLocaleString('ko-KR')}
                <span className="num ml-1.5 text-ink-sub">{won(it.price)}원</span>
              </span>
              <button
                type="button"
                onClick={() => add(it)}
                className="min-h-11 rounded-lg px-3 text-label font-bold text-woori-deep hover:bg-woori-tint"
              >
                담기
              </button>
            </div>
          ))}
        </Card>
      )}

      {linkItems.map((it) => (
        <PriceCompareCard key={it.id} itemId={it.id} />
      ))}

      {/* 배송비를 포함한 총비용을 가장 크게 */}
      <Card>
        <p className="text-label text-ink-sub">배송비 포함 총액</p>
        <p className="num text-display font-bold text-woori-deep">{won(total)}원</p>
        <Divider />
        <KV label="품목 금액" value={`${won(subtotal)}원`} />
        <KV label="배송비" value={`${won(shipping)}원`} />
      </Card>

      {linkItems.length > 0 && (
        <Card tone="amber">
          <HeadRow title={`${linkItems.length}개 품목은 AI가 대신 주문해요`} size="text-base">
            <Pill tone="amberWhite">결제만 직접</Pill>
          </HeadRow>
          <P tone="ink">
            {linkItems.map((it) => `${it.product}(${channelOf(it).source ?? channelOf(it).label})`).join(', ')}
            {'은 앱 연동(API)이 안 되는 곳이에요. 승인하면 AI가 사장님 계정으로 주문서까지 채우고, 결제만 사장님이 해요.'}
          </P>
          <Button variant="outline" to="/orders/agent">
            AI가 {channelOf(linkItems[0]).source ?? channelOf(linkItems[0]).label}에서 대신 주문
          </Button>
        </Card>
      )}

      <div id="basis" className="scroll-mt-24">
      <Card className={hash === '#basis' ? 'ring-2 ring-inset ring-woori-blue' : undefined}>
        <div className="flex items-center gap-1">
          <H2>산출 근거</H2>
          <Tooltip label="발주 수량 계산 방법">
            발주 수량 = 다음 입고까지 예상 소모량 + 안전 재고 − 현재 재고 − 입고 예정량. 날씨 · 요일별 판매량으로 예상 소모량을
            보정해요.
          </Tooltip>
        </div>
        <P tone="ink">
          금·월 비 예보로 우유를 18% 넉넉히 잡았어요. 컵은 쿠팡이 총비용이 더 낮아 쿠팡을 추천했어요.
        </P>
      </Card>
      </div>

      {/* 👍👎 추천 피드백 */}
      <div className="flex items-center gap-2">
        <span className="text-label text-ink-sub">이번 추천이 도움이 됐나요?</span>
        <div className="ml-auto flex gap-1.5">
          {[
            ['up', ThumbsUp, '도움이 됐어요'],
            ['down', ThumbsDown, '도움이 안 됐어요'],
          ].map(([v, Icon, label]) => (
            <button
              key={v}
              type="button"
              aria-label={label}
              aria-pressed={feedback === v}
              onClick={() => sendFeedback(v)}
              className={`flex size-10 items-center justify-center rounded-full border transition-colors ${
                feedback === v ? 'border-woori-deep bg-woori-tint text-woori-deep' : 'border-line text-ink-sub hover:bg-surface-muted'
              }`}
            >
              <Icon size={18} />
            </button>
          ))}
        </div>
      </div>

      <Button variant="outline" to="/orders/recommendation/edit">
        조건 수정
      </Button>
      {/* AI 도우미의 'AI 발주 추천'이 이 영역의 승인 버튼(.assistant-action)으로 안내한다 (assistantModel.js anchor) */}
      <div id="order-recommendation" tabIndex={-1} className="flex flex-col outline-none">
        <ButtonLoading className="assistant-action" loading={sending} loadingText="발주를 보내고 있어요" disabled={items.length === 0} onClick={approve}>
          제안대로 할게요 (승인)
        </ButtonLoading>
      </div>
      <ButtonRow>
        <Button variant="secondary" to="/on-hold">
          보류
        </Button>
        <Button variant="secondary" onClick={() => setRejectOpen(true)}>
          반려
        </Button>
      </ButtonRow>

      <Sheet
        open={rejectOpen}
        onOpenChange={setRejectOpen}
        title="반려하는 이유를 알려주세요"
        description="다음 추천에 반영해요. 비슷한 제안은 7일간 덜 보여 드려요."
        footer={
          <>
            <Button variant="outline" onClick={() => setRejectOpen(false)}>
              취소
            </Button>
            <ButtonLoading disabled={!reason} onClick={reject}>
              반려하기
            </ButtonLoading>
          </>
        }
      >
        <SheetRadioList name="reject-reason" options={REJECT_REASONS} value={reason} onChange={setReason} />
      </Sheet>
    </Screen>
  )
}
