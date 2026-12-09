import { useRef, useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, Divider, Field, H2, HeadRow, KV, P } from '@/components/common/ui'
import { Badge } from '@/components/ui/badge'
import { QuantityInput } from '@/components/ui/quantity-input'
import { InlineError } from '@/components/ui/inline-error'
import { ButtonLoading } from '@/components/ui/loading'
import { Sheet, SheetRadioList } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import { useConfirmReceipt, usePurchaseOrder } from '@/features/purchase/suggestionQueries'
import { canReceive, receivableLines } from '@/features/purchase/suggestionModel'
import { EmptyState } from '@/components/ui/empty-state'
import { SkeletonCard } from '@/components/ui/loading'
import { newId } from '@/utils/id'

const PROBLEM_ERROR_ID = 'receiving-problem-error'
// 28 정정 요청 화면과 같은 요청 종류
const CORRECTION_TYPES = ['재배송', '교환', '환불']

const n = (v) => (v === '' ? 0 : v)
// 있는 날짜인지까지 본다 (2026-02-30 은 서버가 읽지 못해 입고 전체가 400)
const isDate = (text) => /^\d{4}-\d{2}-\d{2}$/.test(text) && !Number.isNaN(Date.parse(text)) && new Date(text).toISOString().slice(0, 10) === text
// 수량은 소수 셋째 자리까지 (서버 @Digits fraction 3). 빼기를 1000분의 1 정수로 해서 2.3 − 1 = 1.2999… 를 막는다
const milli = (v) => Math.round(v * 1000)

/**
 * 27 입고 확인 (UF-14 1~3) — 발주 상세(26)의 [입고 확인]에서 여는 하위 화면. 서버 입고 확정(POST …/purchase-orders/{id}/receipts)
 *   ?order=발주 id : 그 발주에서 더 받을 수량이 남은 줄만
 *   ① 온 품목마다 받은 수량 · 소비기한을 입력 (수량은 구매 단위)
 *   ② 다 받은 뒤 마지막에 한 번만 "파손되거나 잘못 온 게 있나요?" → 있으면 품목별로 파손 · 오배송 수량
 *   정상 = 받은 수량 − 파손 − 오배송. 확정하면 서버가 정상 수량만 재고에 더한다. 받은 수량 0 인 줄은 보내지 않는다 (미입고로 남는다)
 */
export default function ReceivingPage() {
  const [params] = useSearchParams()
  const orderId = params.get('order')
  const order = usePurchaseOrder(orderId)
  const lines = receivableLines(order.data)
  return (
    <Screen title="입고 확인">
      {!orderId ? (
        <EmptyState kind="no-results" title="어떤 발주인지 알 수 없어요" description="발주 현황에서 발주를 골라 입고를 확인해 주세요."
          action={<Button to="/orders">발주 현황으로</Button>} />
      ) : order.isPending ? (
        <SkeletonCard lines={4} />
      ) : order.error ? (
        <Card tone="warn">
          <p role="alert" className="text-label text-danger">{order.error.message}</p>
          <Button variant="outline" onClick={() => order.refetch()}>다시 불러오기</Button>
        </Card>
      ) : !canReceive(order.data) ? (
        <>
          <EmptyState kind="done" title="확인할 입고가 없어요"
            description={['CLOSED', 'CANCELED'].includes(order.data.status) ? '정리하거나 취소한 발주예요.'
              : lines.length === 0 ? '이 발주는 이미 다 받았어요.' : '아직 주문이 들어가지 않은 발주예요.'} />
          <Button variant="outline" to={`/orders/${orderId}`}>발주 상세로</Button>
        </>
      ) : (
        // 입고 줄이 바뀌면(부분 입고 뒤 다시 열기 등) 입력 칸을 새로 만든다
        <ReceivingForm key={lines.map((line) => `${line.id}:${line.remainingQty}`).join('|')} orderId={order.data.id} lines={lines} />
      )}
    </Screen>
  )
}

/**
 * @param lines 발주 상세의 줄 중 더 받을 수량이 남은 줄 — remainingQty: 이번에 받을 수 있는 최대 수량 (주문 − 이미 도착)
 */
function ReceivingForm({ orderId, lines }) {
  const navigate = useNavigate()
  const location = useLocation()
  const confirmReceipt = useConfirmReceipt()
  // 같은 내용을 다시 보낼 때(응답 유실 · 두 번 누름)만 같은 키 — 수량을 고치면 새 키 (서버는 같은 키 · 다른 내용을 409 로 막는다)
  const sent = useRef({ body: null, key: null })
  const DELIVERY = lines.map((line) => ({
    id: line.id,
    key: line.id,
    name: line.itemName ?? line.productName ?? '품목',
    unit: line.purchaseUnit || '개',
    ordered: Number(line.remainingQty),
    total: Number(line.quantity),
    already: Number(line.arrivedQty),
  }))
  const byItem = (fn) => Object.fromEntries(DELIVERY.map((d) => [d.key, fn(d)]))
  const [received, setReceived] = useState(() => byItem((d) => d.ordered))
  const [expires, setExpires] = useState(() => byItem(() => ''))
  const [hasProblem, setHasProblem] = useState(null) // null = 아직 답하지 않음
  const [problem, setProblem] = useState(() => byItem(() => ({ broken: 0, wrong: 0 })))
  const [sheetOpen, setSheetOpen] = useState(false)
  const [correction, setCorrection] = useState(null) // 미리 고르지 않는다

  // 품목별 계산
  const rows = DELIVERY.map((d) => {
    const got = n(received[d.key])
    const bad = hasProblem ? n(problem[d.key].broken) + n(problem[d.key].wrong) : 0
    const receivedError =
      received[d.key] === '' || got < 0 ? `0${d.unit} 이상 입력해 주세요` : got > d.ordered ? `${d.already ? '남은' : '주문'} 수량(${d.ordered}${d.unit})보다 많아요` : ''
    const expiry = (expires[d.key] ?? '').trim()
    const expiryError = got > 0 && expiry && !isDate(expiry) ? '2026-12-31 처럼 있는 날짜로 입력해 주세요' : ''
    return { ...d, got, bad, ok: Math.max(0, got - bad), missing: Math.max(0, d.ordered - got), receivedError, expiry, expiryError }
  })
  const totalBad = rows.reduce((sum, r) => sum + r.bad, 0)
  const over = rows.find((r) => r.bad > r.got)
  const problemError = !hasProblem
    ? ''
    : DELIVERY.some((d) => Object.values(problem[d.key]).some((v) => v === '' || v < 0))
      ? '0개 이상 입력해 주세요'
      : totalBad === 0
        ? '파손이나 오배송 수량을 입력해 주세요'
        : over
          ? `${over.name}은 받은 수량(${over.got}${over.unit})보다 많아요`
          : ''
  const nothing = rows.every((r) => r.got === 0)
  const canConfirm = rows.every((r) => !r.receivedError && !r.expiryError) && !nothing && hasProblem !== null && !problemError
  const needsCorrection = rows.some((r) => r.bad > 0 || r.missing > 0)

  const confirm = () => {
    const body = rows
      .filter((r) => r.got > 0)
      .map((r) => {
        const damagedQty = hasProblem ? n(problem[r.key].broken) : 0
        const wrongQty = hasProblem ? n(problem[r.key].wrong) : 0
        const normalQty = (milli(r.got) - milli(damagedQty) - milli(wrongQty)) / 1000
        return { purchaseOrderItemId: r.id, arrivedQty: r.got, normalQty, damagedQty, wrongQty, expiryDate: r.expiry || null }
      })
    const text = JSON.stringify(body)
    if (sent.current.body !== text) sent.current = { body: text, key: newId() }
    confirmReceipt.mutate(
      { purchaseOrderId: orderId, lines: body, key: sent.current.key },
      {
        onSuccess: () => {
          toast(`${body.length}개 품목 입고를 확인했어요. 정상 수량을 재고에 더했어요`, { tone: 'success' })
          // 발주 상세에서 왔으면 기록을 되돌린다 (상세를 하나 더 쌓으면 뒤로 가기에 상세가 두 번 나온다). 바로 연 화면이면 상세로 바꿔 넣는다
          if (location.key !== 'default') navigate(-1)
          else navigate(`/orders/${orderId}`, { replace: true })
        },
        onError: (err) => toast(err.message, { tone: 'error' }),
      },
    )
  }

  const sendCorrection = () => {
    setSheetOpen(false)
    toast(`${correction} 요청을 보냈어요`)
    navigate('/corrections/c1')
  }

  return (
    <>
      {/* 화면 제목(입고 확인) 아래 안내 한 줄 — 큰 제목을 또 두면 제목이 두 개처럼 보인다 */}
      <p className="text-label text-ink">
        <span className="font-bold text-woori-deep">{DELIVERY.length}개 품목</span>
        <span className="text-ink-sub"> · 받은 수량을 확인해 주세요</span>
      </p>

      {/* ① 품목마다 받은 수량 */}
      {rows.map((r) => (
        <Card key={r.key}>
          <HeadRow title={r.name} size="text-base">
            {r.got === r.ordered && !r.receivedError ? <Badge status="done">주문과 같음</Badge> : <Badge>확인 필요</Badge>}
          </HeadRow>
          {r.already > 0 ? (
            <KV label="주문 · 이미 받음 · 남음" value={`${r.total} · ${r.already} · ${r.ordered}${r.unit}`} />
          ) : (
            <KV label="주문 수량" value={`${r.ordered}${r.unit}`} />
          )}
          <div className="flex flex-col gap-2">
            <div className="flex items-center gap-3">
              <label htmlFor={`receiving-${r.key}`} className="text-label font-medium text-ink">
                받은 수량
              </label>
              <div className="ml-auto">
                <QuantityInput
                  id={`receiving-${r.key}`}
                  value={received[r.key]}
                  onChange={(v) => setReceived((s) => ({ ...s, [r.key]: v }))}
                  min={0}
                  max={r.ordered}
                  unit={r.unit}
                  invalid={!!r.receivedError}
                  errorId={`receiving-${r.key}-error`}
                />
              </div>
            </div>
            <InlineError id={`receiving-${r.key}-error`}>
              {r.receivedError || (r.missing > 0 ? `${r.missing}${r.unit} 덜 왔어요. 미입고로 남겨요.` : '')}
            </InlineError>
          </div>
          <Field
            label="소비기한 (선택)"
            placeholder="2026-12-31"
            value={expires[r.key]}
            onChange={(e) => setExpires((s) => ({ ...s, [r.key]: e.target.value }))}
          />
          <InlineError id={`receiving-${r.key}-expiry-error`}>{r.expiryError}</InlineError>
        </Card>
      ))}

      {/* ② 다 받은 뒤 한 번만 묻는다 — 답해야 확정할 수 있다 */}
      <Card>
        <fieldset className="flex flex-col gap-2">
          <legend className="mb-2 text-body font-bold text-ink">파손되거나 잘못 온 게 있나요?</legend>
          <div className="grid grid-cols-2 gap-2">
            {[
              [false, '없어요'],
              [true, '있어요'],
            ].map(([value, label]) => (
              <button
                key={label}
                type="button"
                aria-pressed={hasProblem === value}
                onClick={() => setHasProblem(value)}
                className={`h-11 rounded-input border text-label font-bold focus-visible:outline-2 focus-visible:outline-woori-blue ${
                  hasProblem === value ? 'border-woori-deep bg-woori-deep text-white' : 'border-line bg-white text-ink hover:bg-surface-muted'
                }`}
              >
                {label}
              </button>
            ))}
          </div>
          {hasProblem && (
            <div className="flex flex-col gap-3 pt-2">
              <P small>문제가 있는 품목에만 수량을 넣어 주세요.</P>
              {rows.map((r) => (
                <div key={r.key} className="flex flex-col gap-2 rounded-input bg-white p-3">
                  <p className="text-label font-bold text-ink">
                    {r.name} <span className="font-normal text-ink-sub">· 받은 {r.got}{r.unit}</span>
                  </p>
                  {[
                    ['broken', '파손', 'text-danger'],
                    ['wrong', '오배송', 'text-ink'],
                  ].map(([k, label, tone]) => (
                    <div key={k} className="flex items-center gap-3">
                      <label htmlFor={`receiving-${r.key}-${k}`} className={`w-14 text-label font-medium ${tone}`}>
                        {label}
                      </label>
                      <div className="ml-auto">
                        <QuantityInput
                          id={`receiving-${r.key}-${k}`}
                          value={problem[r.key][k]}
                          onChange={(v) => setProblem((s) => ({ ...s, [r.key]: { ...s[r.key], [k]: v } }))}
                          min={0}
                          max={r.got}
                          unit={r.unit}
                          errorId={PROBLEM_ERROR_ID}
                        />
                      </div>
                    </div>
                  ))}
                </div>
              ))}
              <InlineError id={PROBLEM_ERROR_ID}>{problemError}</InlineError>
            </div>
          )}
        </fieldset>
      </Card>

      {/* 답한 뒤 품목별 반영 결과 */}
      {hasProblem !== null && (
        <Card tone="line">
          <H2>재고에 반영돼요</H2>
          {rows.map((r) => (
            <div key={r.key} className="flex flex-col gap-1">
              <KV label={`${r.name} 정상`} value={`+${r.ok}${r.unit}`} tone="deep" />
              {r.bad > 0 && <KV label="보류 (파손·오배송)" value={`${r.bad}${r.unit}`} tone="warn" />}
              {r.missing > 0 && <KV label="미입고" value={`${r.missing}${r.unit}`} />}
            </div>
          ))}
          <Divider />
          <P tone="mute" small>
            정상으로 확정한 수량만 재고에 더해요. 파손·오배송은 따로 보류해 둬요.
          </P>
        </Card>
      )}

      <ButtonLoading loading={confirmReceipt.isPending} loadingText="재고에 더하고 있어요" disabled={!canConfirm} onClick={confirm}>
        {nothing ? '받은 수량을 입력해 주세요' : hasProblem === null ? '파손 여부를 골라 주세요' : '입고 확정'}
      </ButtonLoading>
      {canConfirm && needsCorrection && (
        <Button variant="outline" onClick={() => setSheetOpen(true)}>
          정정 요청 (부족·파손·오배송)
        </Button>
      )}

      <Sheet
        open={sheetOpen}
        onOpenChange={setSheetOpen}
        title="무엇을 요청할까요?"
        description={rows
          .filter((r) => r.bad > 0 || r.missing > 0)
          .map((r) => `${r.name} · 보류 ${r.bad}${r.unit} · 미입고 ${r.missing}${r.unit}`)
          .join(' / ')}
        footer={
          <>
            <Button variant="outline" to="/corrections/new">
              자세히 작성
            </Button>
            <ButtonLoading disabled={!correction} onClick={sendCorrection}>
              요청 보내기
            </ButtonLoading>
          </>
        }
      >
        <SheetRadioList name="correction" options={CORRECTION_TYPES} value={correction} onChange={setCorrection} />
        <P small>사진 · 메모는 '자세히 작성'에서 붙일 수 있어요.</P>
      </Sheet>
    </>
  )
}
